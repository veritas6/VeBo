package com.weiboreopen.app

import android.content.res.AssetManager
import okhttp3.EventListener

internal interface LocalFixtures : AutoCloseable {
    val origin: String
    val imageEventListener: EventListener? get() = null

    fun media(): Map<String, ByteArray>

    fun configureDirectMessages(unavailable: Boolean)

    fun configureReadFailure(kind: String?)

    fun configureDmReadStage(stage: String?)

    fun configureMuteComparison(enabled: Boolean)

    fun configureReadingBc(
        enabled: Boolean,
        calibratedB: Boolean,
        timeOrder: Boolean,
    )

    fun configureProfileRelations(enabled: Boolean)

    fun configureDetailPages(enabled: Boolean)
}

internal val AssetManager.localFixtures: LocalFixtures? get() = null

internal fun AssetManager.configuredLocalFixtures(options: FixtureReadOptions?): LocalFixtures? =
    localFixtures?.apply {
        configureDirectMessages(options?.dmUnavailable == true)
        configureReadFailure(options?.readFailure)
        configureDmReadStage(options?.dmReadStage)
        configureMuteComparison(options?.muteComparison == true)
        configureReadingBc(
            options?.readingBc == true,
            options?.readingBCalibrated == true,
            options?.readingTimeOrder == true,
        )
        configureProfileRelations(options?.profileRelations == true)
        configureDetailPages(options?.detailPages == true)
    }
