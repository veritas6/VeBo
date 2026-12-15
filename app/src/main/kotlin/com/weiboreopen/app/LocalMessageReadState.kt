package com.weiboreopen.app

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.weiboreopen.core.DirectMessageEntry
import com.weiboreopen.core.DirectMessageThread
import com.weiboreopen.core.UnreadSummary
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.security.MessageDigest

/** Acknowledges observed unread counts locally, without claiming a server-side receipt. */
internal class LocalMessageReadState(
    context: Context,
    private val scope: String,
    snapshot: JSONObject,
) {
    constructor(
        context: Context,
        scope: String,
    ) : this(context, scope, read(context, scope))

    private val prefs by lazy { context.getSharedPreferences("local_message_read", Context.MODE_PRIVATE) }
    private val ledger = snapshot
    private var observedSummary = UnreadSummary()
    private var observedThreads: List<DirectMessageThread>? = null
    private var directObservationCurrent by mutableStateOf(false)
    private var ledgerRevision by mutableLongStateOf(0L)

    init {
        // Earlier versions stored the whole DM total as a second acknowledgement.
        if (!ledger.optBoolean("splitMessages")) {
            ledger.put("messages", (ledger.optInt("messages") - acknowledgedThreads()).coerceAtLeast(0))
            ledger.put("splitMessages", true)
        }
    }

    val summary: UnreadSummary
        get() {
            val known = observedThreads
            val unread =
                if (known == null) {
                    (observedSummary.directMessages - acknowledgedThreads() - ledger.optInt("messages"))
                        .coerceAtLeast(0)
                } else {
                    val residual = (observedSummary.directMessages - known.sumOf { it.unreadCount }).coerceAtLeast(0)
                    visibleThreads(known).sumOf { it.unreadCount } +
                        (residual - ledger.optInt("messages")).coerceAtLeast(0)
                }
            return observedSummary.mapCounts { key, count -> visibleCount(key, count) }.copy(directMessages = unread)
        }

    fun observe(summary: UnreadSummary): UnreadSummary {
        if (observedSummary.directMessages != summary.directMessages) invalidateDirectObservation()
        observedSummary = summary
        summary.mapCounts { key, count -> if (key == "messages") count else remaining(key, count) }
        remaining("messages", unlistedMessages())
        persist()
        return this.summary
    }

    fun observe(threads: List<DirectMessageThread>): List<DirectMessageThread> {
        observedThreads = threads
        directObservationCurrent = true
        val result = threads.map { it.copy(unreadCount = remaining(threadKey(it), it.unreadCount)) }
        val present = threads.mapTo(mutableSetOf(), ::threadKey)
        ledger
            .keys()
            .asSequence()
            .filter {
                it.startsWith(
                    "thread:",
                ) &&
                    it !in present
            }.toList()
            .forEach { ledger.remove(it) }
        persist()
        return result
    }

    fun acknowledge(): UnreadSummary {
        observedSummary.mapCounts { key, count ->
            ledger.put(key, if (key == "messages") unlistedMessages() else count)
            0
        }
        observedThreads.orEmpty().forEach { ledger.put(threadKey(it), it.unreadCount) }
        persist()
        return summary
    }

    fun invalidateDirectObservation() {
        directObservationCurrent = false
    }

    fun canAcknowledgeDirectMessages(expected: List<DirectMessageThread>): Boolean =
        directObservationCurrent &&
            observedThreads === expected &&
            expected.any { !it.lastMessageId.isNullOrBlank() && visibleCount(threadKey(it), it.unreadCount) > 0 }

    /** Do not acknowledge the residual aggregate or any unidentifiable/newer version. */
    fun acknowledgeDirectMessages(expected: List<DirectMessageThread>): Boolean {
        if (!canAcknowledgeDirectMessages(expected)) return false
        expected.filter { !it.lastMessageId.isNullOrBlank() }.forEach { ledger.put(threadKey(it), it.unreadCount) }
        persist()
        return true
    }

    fun acknowledgeThread(
        peerId: String,
        history: List<DirectMessageEntry>,
        fallbackThread: DirectMessageThread? = null,
        serverConfirmedEmpty: Boolean = false,
    ): UnreadSummary {
        val thread =
            observedThreads?.firstOrNull { it.peer.id == peerId }
                ?: fallbackThread?.takeIf { it.peer.id == peerId }
                ?: return summary
        // Acknowledge if a successful history contains the observed version, or if the server explicitly
        // returned an empty history for a virtual/service thread (e.g. 热搜简报).
        val matching =
            history.any { entry ->
                val inConversation = entry.fromSelf || entry.senderId == peerId
                inConversation && matchesObservedMessage(thread, entry)
            } ||
                (serverConfirmedEmpty && history.isEmpty())
        if (matching) {
            ledger.put(threadKey(thread), thread.unreadCount)
            persist()
        }
        return summary
    }

    private fun matchesObservedMessage(
        thread: DirectMessageThread,
        entry: DirectMessageEntry,
    ): Boolean =
        thread.lastMessageId?.let { it == entry.id }
            ?: (entry.text == thread.lastText && entry.createdAt == thread.updatedAt)

    private fun acknowledgedThreads(): Int =
        ledger
            .keys()
            .asSequence()
            .filter { it.startsWith("thread:") }
            .sumOf { ledger.optInt(it).coerceAtLeast(0) }

    private fun unlistedMessages(): Int {
        val listed = observedThreads?.sumOf { it.unreadCount } ?: acknowledgedThreads()
        return (observedSummary.directMessages - listed).coerceAtLeast(0)
    }

    private fun visibleCount(
        key: String,
        count: Int,
    ): Int = (count - ledger.optInt(key)).coerceAtLeast(0)

    fun visibleThreads(threads: List<DirectMessageThread>): List<DirectMessageThread> {
        if (ledgerRevision < 0L) return threads
        return threads.map { it.copy(unreadCount = visibleCount(threadKey(it), it.unreadCount)) }
    }

    private fun remaining(
        key: String,
        count: Int,
    ): Int {
        val acknowledged = ledger.optInt(key).coerceIn(0, count.coerceAtLeast(0))
        if (ledger.has(key)) ledger.put(key, acknowledged)
        return (count - acknowledged).coerceAtLeast(0)
    }

    private fun persist() {
        ledgerRevision++
        prefs.edit().putString(scope, ledger.toString()).apply()
    }

    private fun threadKey(thread: DirectMessageThread): String {
        // A legacy timestamp acknowledgement cannot prove that a newly identifiable ID was read.
        val version = thread.lastMessageId?.let { "id:$it" } ?: thread.updatedAt.toString()
        val key = "${thread.peer.id}:$version"
        return "thread:" +
            MessageDigest.getInstance("SHA-256").digest(key.toByteArray()).joinToString("") { "%02x".format(it) }
    }

    companion object {
        suspend fun loadSnapshot(
            context: Context,
            scope: String,
        ): JSONObject = withContext(Dispatchers.IO) { read(context, scope) }

        private fun read(
            context: Context,
            scope: String,
        ): JSONObject {
            val prefs = context.getSharedPreferences("local_message_read", Context.MODE_PRIVATE)
            return runCatching { JSONObject(prefs.getString(scope, null).orEmpty()) }.getOrElse { JSONObject() }
        }
    }
}

/** Keep an isolated scenario's ledger across restart without sharing it with other scenarios. */
internal fun messageReadScopeFor(
    accountScope: String,
    fixtureId: String?,
): String {
    val validId = fixtureId?.takeIf { fixtureMessageScopePattern.matches(it) }
    return if (BuildConfig.DEBUG && accountScope == "loopback-isolated" && validId != null) {
        "$accountScope:$validId"
    } else {
        accountScope
    }
}

private val fixtureMessageScopePattern = Regex("[0-9a-f]{32}")

private fun UnreadSummary.mapCounts(transform: (String, Int) -> Int): UnreadSummary =
    UnreadSummary(
        comments = transform("comments", comments),
        mentions = transform("mentions", mentions),
        likes = transform("likes", likes),
        followers = transform("followers", followers),
        directMessages = transform("messages", directMessages),
    )
