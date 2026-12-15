package com.weiboreopen.app.ui.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CastDeviceUiStateTest {
    @Test
    fun `loopback playback disables the system player and explains why`() {
        val state = CastDeviceUiState(systemPlayerEnabled = systemPlayerAvailable("http://127.0.0.1:9860/video.mp4"))
        assertFalse(state.systemPlayerEnabled)
        assertEquals("离线样本暂不支持系统投屏", state.systemPlayerHint)
    }

    @Test
    fun `public HTTPS playback enables the system player`() {
        val state =
            CastDeviceUiState(systemPlayerEnabled = systemPlayerAvailable("https://video.weibocdn.com/video.mp4"))
        assertTrue(state.systemPlayerEnabled)
        assertNull(state.systemPlayerHint)
    }
}
