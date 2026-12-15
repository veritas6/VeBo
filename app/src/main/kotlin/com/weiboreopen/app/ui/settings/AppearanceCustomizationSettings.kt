package com.weiboreopen.app.ui.settings

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.weiboreopen.app.design.MagneticSegmentedControl
import com.weiboreopen.core.AvatarShape
import com.weiboreopen.core.ReaderPreferences

@Composable
internal fun AppearanceCustomizationSettings(
    preferences: ReaderPreferences,
    onAction: (SettingsAction) -> Unit,
    modifier: Modifier = Modifier,
) {
    SettingsSection("头像样式", modifier) {
        MagneticSegmentedControl(
            labels = AvatarShape.entries.map { it.label },
            selectedIndex = preferences.mediaReading.avatarShape.ordinal,
            onSelect = { index ->
                onAction(
                    SettingsAction.UpdateMediaReadingPreferences { it.copy(avatarShape = AvatarShape.entries[index]) },
                )
            },
        )
    }
}
