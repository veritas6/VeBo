package com.weiboreopen.core.engine

import androidx.compose.runtime.Immutable
import com.weiboreopen.core.AdSignals
import com.weiboreopen.core.PostMedia
import com.weiboreopen.core.Status
import com.weiboreopen.core.TimelineContentFilter
import kotlinx.serialization.Serializable

@Immutable
@Serializable
enum class MuteRuleType { KEYWORD, USER_ID, USER_NAME, TOPIC, SOURCE, BLOCKED_USER }

@Immutable
@Serializable
data class MuteRule(
    val id: String,
    val type: MuteRuleType,
    val pattern: String,
    val enabled: Boolean = true,
    val createdAtMs: Long = 0L,
)

@Immutable
sealed interface FilterDecision {
    data object Keep : FilterDecision

    @Immutable
    data class Filtered(
        val reason: String,
        val isAd: Boolean,
        val matchedRuleId: String? = null,
    ) : FilterDecision
}

@Immutable
data class FilteredFeedResult(
    val visiblePosts: List<Status>,
    val adBlockedCount: Int,
    val ruleBlockedCount: Int,
)

object ContentFilterEngine {
    @Volatile
    private var cachedRules: Pair<List<MuteRule>, CompiledMuteRules>? = null

    fun evaluate(
        status: Status,
        rules: List<MuteRule>,
        hiddenStatusIds: Set<String> = emptySet(),
        filterAds: Boolean = true,
        contentFilter: TimelineContentFilter = TimelineContentFilter.All,
        hideRecentLikes: Boolean = false,
    ): FilterDecision =
        evaluateCompiled(status, compile(rules), hiddenStatusIds, filterAds, contentFilter, hideRecentLikes)

    /** The local-visibility count includes posts hidden by the caller's undoable action. */
    fun filterFeed(
        posts: List<Status>,
        rules: List<MuteRule>,
        hiddenIds: Set<String> = emptySet(),
        filterAds: Boolean = true,
        contentFilter: TimelineContentFilter = TimelineContentFilter.All,
        hideRecentLikes: Boolean = false,
    ): FilteredFeedResult {
        if (posts.isEmpty()) return FilteredFeedResult(emptyList(), 0, 0)
        val compiled = compile(rules)
        val visible = ArrayList<Status>(posts.size)
        var ads = 0
        var local = 0
        for (post in posts) {
            when (
                val decision =
                    evaluateCompiled(post, compiled, hiddenIds, filterAds, contentFilter, hideRecentLikes)
            ) {
                FilterDecision.Keep -> visible.add(post)
                is FilterDecision.Filtered -> if (decision.isAd) ads++ else local++
            }
        }
        return FilteredFeedResult(visible, ads, local)
    }

    private fun compile(rules: List<MuteRule>): CompiledMuteRules {
        val snapshot = cachedRules
        return when {
            rules.isEmpty() -> CompiledMuteRules.EMPTY
            snapshot != null && snapshot.first == rules -> snapshot.second
            else -> CompiledMuteRules.from(rules).also { cachedRules = rules.toList() to it }
        }
    }

    private fun evaluateCompiled(
        status: Status,
        compiled: CompiledMuteRules,
        hiddenIds: Set<String>,
        filterAds: Boolean,
        contentFilter: TimelineContentFilter,
        hideRecentLikes: Boolean,
    ): FilterDecision =
        when {
            filterAds && anyInChain(status) { it.details.ads.isPromotion() } -> AD_FILTERED
            hiddenIds.isNotEmpty() && status.id in hiddenIds -> HIDDEN_FILTERED
            hideRecentLikes && anyInChain(status) { it.details.ads.isRecentLike() } -> RECENT_LIKE_FILTERED
            !contentFilter.accepts(status) -> CONTENT_TYPE_FILTERED
            else ->
                compiled
                    .firstMatchedRuleId(status)
                    ?.let { FilterDecision.Filtered("已屏蔽", isAd = false, matchedRuleId = it) }
                    ?: FilterDecision.Keep
        }

    private val AD_FILTERED = FilterDecision.Filtered("广告", isAd = true)
    private val HIDDEN_FILTERED = FilterDecision.Filtered("已隐藏", isAd = false)
    private val RECENT_LIKE_FILTERED = FilterDecision.Filtered("近期点赞或打赏", isAd = false)
    private val CONTENT_TYPE_FILTERED = FilterDecision.Filtered("内容类型", isAd = false)
}

private inline fun anyInChain(
    status: Status,
    predicate: (Status) -> Boolean,
): Boolean {
    var cur: Status? = status
    var matched = false
    while (cur != null && !matched) {
        matched = predicate(cur)
        cur = cur.repost
    }
    return matched
}

// Matches Kotlin Char.equals(other, ignoreCase = true) char-for-char across all UTF-16 code units.
private fun foldChar(ch: Char): Char = ch.uppercaseChar().lowercaseChar()

private fun foldString(value: String): String {
    val chars = CharArray(value.length)
    for (i in value.indices) chars[i] = foldChar(value[i])
    return String(chars)
}

private class AhoCorasickMatcher(
    patterns: List<Pair<String, Int>>,
) {
    private class Node {
        val next = HashMap<Char, Node>(INITIAL_EDGE_CAPACITY)
        var fail: Node? = null
        var minRuleIndex: Int = Int.MAX_VALUE
    }

    private val root = Node()

    init {
        for ((pattern, ruleIndex) in patterns) {
            var node = root
            for (ch in pattern) node = node.next.getOrPut(foldChar(ch)) { Node() }
            if (ruleIndex < node.minRuleIndex) node.minRuleIndex = ruleIndex
        }
        buildFailureLinks()
    }

    private fun buildFailureLinks() {
        val queue = ArrayDeque<Node>()
        for (child in root.next.values) {
            child.fail = root
            queue.addLast(child)
        }
        while (queue.isNotEmpty()) {
            val current = queue.removeFirst()
            for ((ch, child) in current.next) {
                var f = current.fail
                while (f != null && ch !in f.next) f = f.fail
                val target = f?.next?.get(ch) ?: root
                child.fail = target
                if (target.minRuleIndex < child.minRuleIndex) child.minRuleIndex = target.minRuleIndex
                queue.addLast(child)
            }
        }
    }

    fun earliestMatch(
        text: String,
        upperBound: Int,
    ): Int {
        var best = upperBound
        var node = root
        var i = 0
        while (i < text.length && best > 0) {
            val ch = foldChar(text[i++])
            var next = node.next[ch]
            while (next == null && node !== root) {
                node = node.fail ?: root
                next = node.next[ch]
            }
            node = next ?: root
            if (node.minRuleIndex < best) best = node.minRuleIndex
        }
        return best
    }

    private companion object {
        const val INITIAL_EDGE_CAPACITY = 4
    }
}

private class CompiledMuteRules(
    private val ids: List<String>,
    private val userIds: Map<String, Int>,
    private val userNames: Map<String, Int>,
    private val topics: Map<String, Int>,
    private val keywords: AhoCorasickMatcher?,
    private val sources: AhoCorasickMatcher?,
) {
    fun firstMatchedRuleId(status: Status): String? {
        if (ids.isEmpty()) return null
        var best = Int.MAX_VALUE
        var cur: Status? = status
        while (cur != null && best > 0) {
            best = matchSingle(cur, best)
            cur = cur.repost
        }
        return if (best < ids.size) ids[best] else null
    }

    private fun matchSingle(
        status: Status,
        currentBest: Int,
    ): Int {
        var best = matchAuthor(status, currentBest)
        if (best > 0 && topics.isNotEmpty() && '#' in status.text) best = matchTopics(status.text, best)
        if (best > 0 && keywords != null && status.text.isNotEmpty()) best = keywords.earliestMatch(status.text, best)
        val source = status.sourceLabel
        if (best > 0 && sources != null && !source.isNullOrEmpty()) best = sources.earliestMatch(source, best)
        return best
    }

    private fun matchAuthor(
        status: Status,
        currentBest: Int,
    ): Int {
        var best = currentBest
        if (userIds.isNotEmpty()) userIds[foldString(status.author.id)]?.let { best = minOf(best, it) }
        if (best > 0 && userNames.isNotEmpty()) {
            userNames[foldString(status.author.name)]?.let { best = minOf(best, it) }
        }
        return best
    }

    private fun matchTopics(
        text: String,
        upperBound: Int,
    ): Int {
        var best = upperBound
        var i = 0
        while (i < text.length && best > 0) {
            val open = text.indexOf('#', i)
            if (open < 0 || open + 1 >= text.length) break
            val close = findTopicClose(text, open + 1)
            best = checkTopicSlice(text, open, close, best)
            i = if (close < 0) text.length else close + 1
        }
        return best
    }

    private fun checkTopicSlice(
        text: String,
        open: Int,
        close: Int,
        currentBest: Int,
    ): Int {
        val inner = if (close > open + 1) text.substring(open + 1, close).trim() else ""
        val hit = if (inner.isNotEmpty()) topics[foldString(inner)] else null
        return if (hit != null && hit < currentBest) hit else currentBest
    }

    private fun findTopicClose(
        text: String,
        from: Int,
    ): Int {
        var p = from
        var found = -1
        while (p < text.length && found < 0) {
            val c = text[p]
            if (c == '#' || c == '\r' || c == '\n') found = p else p++
        }
        return found
    }

    private class Builder(
        capacity: Int,
    ) {
        val ids = ArrayList<String>(capacity)
        val userIds = HashMap<String, Int>()
        val userNames = HashMap<String, Int>()
        val topics = HashMap<String, Int>()
        val keywords = ArrayList<Pair<String, Int>>()
        val sources = ArrayList<Pair<String, Int>>()

        fun add(
            rule: MuteRule,
            pattern: String,
        ) {
            val idx = ids.size
            ids.add(rule.id)
            when (rule.type) {
                MuteRuleType.USER_ID, MuteRuleType.BLOCKED_USER -> userIds.putIfAbsent(foldString(pattern), idx)
                MuteRuleType.USER_NAME -> userNames.putIfAbsent(foldString(pattern), idx)
                MuteRuleType.TOPIC -> topics.putIfAbsent(foldString(pattern), idx)
                MuteRuleType.KEYWORD -> keywords.add(pattern to idx)
                MuteRuleType.SOURCE -> sources.add(pattern to idx)
            }
        }

        fun build(): CompiledMuteRules =
            if (ids.isEmpty()) {
                EMPTY
            } else {
                CompiledMuteRules(
                    ids,
                    userIds,
                    userNames,
                    topics,
                    keywords.takeIf { it.isNotEmpty() }?.let(::AhoCorasickMatcher),
                    sources.takeIf { it.isNotEmpty() }?.let(::AhoCorasickMatcher),
                )
            }
    }

    companion object {
        val EMPTY = CompiledMuteRules(emptyList(), emptyMap(), emptyMap(), emptyMap(), null, null)

        fun from(rules: List<MuteRule>): CompiledMuteRules {
            val builder = Builder(rules.size)
            for (rule in rules) {
                normalizedRulePattern(rule)?.let { builder.add(rule, it) }
            }
            return builder.build()
        }

        private fun normalizedRulePattern(rule: MuteRule): String? {
            if (!rule.enabled) return null
            val trimmed = rule.pattern.trim()
            val pattern = if (rule.type == MuteRuleType.TOPIC) trimmed.removeSurrounding("#").trim() else trimmed
            return pattern.takeIf(String::isNotEmpty)
        }
    }
}

private val promotionTitles = arrayOf("广告", "推广", "热门内容", "推荐", "大家正在看", "赞助")

private fun AdSignals.isPromotion(): Boolean =
    isAd || type == 1 || (state ?: 0) != 0 || title.containsAny(promotionTitles)

private val recentLikeTitles = arrayOf("赞过", "打赏", "最近赞")

private fun AdSignals.isRecentLike(): Boolean = title.containsAny(recentLikeTitles)

private fun String?.containsAny(needles: Array<String>): Boolean =
    this != null && needles.any { contains(it, ignoreCase = true) }

private fun TimelineContentFilter.accepts(status: Status): Boolean =
    when (this) {
        TimelineContentFilter.All -> true
        TimelineContentFilter.OriginalOnly -> status.repost == null
        TimelineContentFilter.ImagesOnly -> anyInChain(status) { it.media.any { m -> m is PostMedia.Picture } }
        TimelineContentFilter.VideosOnly -> anyInChain(status) { it.media.any { m -> m is PostMedia.Video } }
    }
