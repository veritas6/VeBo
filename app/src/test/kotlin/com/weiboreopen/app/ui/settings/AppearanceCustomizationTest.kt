package com.weiboreopen.app.ui.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.weiboreopen.app.awaitHydration
import com.weiboreopen.core.AvatarShape
import com.weiboreopen.core.ReaderPreferencesStore
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w411dp-h891dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AppearanceCustomizationTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun appearanceOmitsDrawerCoverAndOffersThreeAvatarShapes() {
        val context = RuntimeEnvironment.getApplication()
        val name = "appearance-${UUID.randomUUID()}"
        val store = ReaderPreferencesStore(context, name).awaitHydration()
        compose.setContent {
            val preferences by store.preferences.collectAsState()
            Column(Modifier.verticalScroll(rememberScrollState())) {
                AppearanceSettings(SettingsUiState(readerPreferences = preferences), { action ->
                    store.update { action.applyToReaderPreferences(it) }
                })
            }
        }
        compose.onNodeWithText("侧栏封面").assertDoesNotExist()
        compose.onNodeWithText("选择侧栏封面").assertDoesNotExist()
        compose.onNodeWithText("圆形").assertIsSelected()
        AvatarShape.entries.forEach { shape ->
            compose.onNodeWithText(shape.label).performClick().assertIsSelected()
            val reloaded = ReaderPreferencesStore(context, name).awaitHydration().preferences.value
            assertEquals(shape, reloaded.mediaReading.avatarShape)
        }
    }
}
