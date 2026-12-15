package com.weiboreopen.app

import android.content.res.AssetManager
import android.os.SystemClock
import com.weiboreopen.core.LoopbackFixtureServer
import okhttp3.EventListener

internal class LocalFixtures(
    private val assets: AssetManager,
    port: Int = fixturePort(startupTrial = false),
) : AutoCloseable {
    // Persisted fixture media URLs must remain reachable after the process restarts.
    private val server =
        LoopbackFixtureServer(assets, port) { pagination ->
            android.util.Log.d("WeiboFixture", if (pagination) "timeline_more" else "timeline_refresh")
        }
    val origin: String = server.origin
    var imageEventListener: EventListener? = null
        private set

    fun configureDirectMessages(unavailable: Boolean) {
        server.directMessageContactsUnavailable = unavailable
    }

    fun configureReadFailure(
        kind: String?,
        readingNeighborTrialId: String? = null,
        imageTrialId: String? = null,
    ) {
        server.failOnce(kind, readingNeighborTrialId)
        imageEventListener =
            imageTrialId?.let {
                server.configureImageObservation(it, SystemClock::elapsedRealtimeNanos)
            }
    }

    fun configureDmReadStage(stage: String?) = server.configureDmReadStage(stage)

    fun configureMuteComparison(enabled: Boolean) = server.configureMuteComparison(enabled)

    fun configureWriteDiagnostics(enabled: Boolean) = server.configureWriteDiagnostics(enabled)

    fun configureReadingBc(
        enabled: Boolean,
        calibratedB: Boolean,
        timeOrder: Boolean,
    ) = server.configureReadingBc(enabled, calibratedB, timeOrder)

    fun configureProfileRelations(enabled: Boolean) = server.configureProfileRelations(enabled)

    fun configureDetailPages(enabled: Boolean) = server.configureDetailPages(enabled)

    fun media(): Map<String, ByteArray> =
        assets.list("sanitized/media").orEmpty().associate { name ->
            "media/$name" to assets.open("sanitized/media/$name").use { it.readBytes() }
        }

    override fun close() = server.close()
}

private const val FIXTURE_PORT = 18765
private const val STARTUP_FIXTURE_PORT = 18766

private fun fixturePort(startupTrial: Boolean): Int =
    when {
        System.getProperty("com.weiboreopen.test.ephemeralFixtures") == "true" -> 0
        startupTrial -> STARTUP_FIXTURE_PORT
        else -> FIXTURE_PORT
    }

internal val AssetManager.localFixtures: LocalFixtures? get() = LocalFixtures(this)

internal fun AssetManager.configuredLocalFixtures(options: FixtureReadOptions?): LocalFixtures? =
    LocalFixtures(this, fixturePort(options?.startupTrial == true)).apply {
        configureDirectMessages(options?.dmUnavailable == true)
        val storageScope = persistentFixtureScope(true, options?.storageId)
        val failure =
            options?.readFailure.takeUnless {
                it in
                    setOf(
                        "favorites-2-held",
                        "group-switch-refresh",
                        "short-id",
                        "image-request-observation",
                        "offline-source",
                        "image-save-mixed",
                        "live-corrupt",
                        "media-denied-403",
                        "media-denied-414",
                        "group-create",
                        "group-rename",
                        "group-delete",
                    ) &&
                    storageScope == null ||
                    it?.startsWith("start-refresh-") == true &&
                    options?.startupTrial != true
            }
        configureReadFailure(
            failure,
            options?.storageId.takeIf { options?.holdsReadingNeighbor == true },
            options?.storageId.takeIf { failure == "image-request-observation" },
        )
        configureDmReadStage(options?.dmReadStage)
        configureMuteComparison(options?.muteComparison == true)
        configureWriteDiagnostics(storageScope != null)
        configureReadingBc(
            options?.readingBc == true,
            options?.readingBCalibrated == true,
            options?.readingTimeOrder == true,
        )
        configureProfileRelations(options?.profileRelations == true)
        configureDetailPages(options?.detailPages == true)
        if (failure == "offline-source") {
            close()
            android.util.Log.d("WeiboFixture", "offline_source=closed")
        }
    }
