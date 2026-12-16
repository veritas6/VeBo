package com.weiboreopen.app.ui.settings

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.weiboreopen.app.design.MagneticSegmentedControl
import com.weiboreopen.app.design.WeiboButton
import com.weiboreopen.app.design.WeiboButtonVariant
import com.weiboreopen.app.design.WeiboHairlineDivider
import com.weiboreopen.app.ui.components.CapsuleTextField
import com.weiboreopen.core.LongImageMediaMode
import com.weiboreopen.core.PictureReadingPreferences
import com.weiboreopen.core.engine.normalizedAlbumName

@Composable
internal fun PictureSettings(
    prefs: PictureReadingPreferences,
    update: ((PictureReadingPreferences) -> PictureReadingPreferences) -> Unit,
) {
    SettingsSection("图片与保存") {
        PreferenceLabel("图片清晰度")
        MagneticSegmentedControl(
            labels = listOf("原图", "标清"),
            selectedIndex = if (prefs.viewOriginal) 0 else 1,
            onSelect = { index -> update { it.copy(viewOriginal = index == 0) } },
        )
        WeiboHairlineDivider()
        ReadingSwitch("列表优先加载小图", prefs.preferSmallImages) { value -> update { it.copy(preferSmallImages = value) } }
        WeiboHairlineDivider()
        ReadingSwitch("列表自动播放动图", prefs.animateFeedImages) { value -> update { it.copy(animateFeedImages = value) } }
        WeiboHairlineDivider()
        ReadingSwitch("时间线停稳再加载图片", prefs.loadImagesWhenIdle) { value ->
            update { it.copy(loadImagesWhenIdle = value) }
        }
        WeiboHairlineDivider()
        ReadingSwitch("默认保存原图", prefs.saveOriginal) { value -> update { it.copy(saveOriginal = value) } }
        WeiboHairlineDivider()
        PreferenceLabel("保存长图图片方式")
        MagneticSegmentedControl(
            labels = LongImageMediaMode.entries.map { it.label },
            selectedIndex = prefs.longImageMediaMode.ordinal,
            onSelect = { index -> update { it.copy(longImageMediaMode = LongImageMediaMode.entries[index]) } },
        )
        WeiboHairlineDivider()
        ReadingSwitch("压缩上传的 JPEG 图片", prefs.compressJpegUploads) { value ->
            update { it.copy(compressJpegUploads = value) }
        }
        SettingsNote("最长边 2048px，保留动图原文件。")
        WeiboHairlineDivider()
        AlbumRow("图片保存相册", "Pictures", prefs.pictureAlbum) { value -> update { it.copy(pictureAlbum = value) } }
        WeiboHairlineDivider()
        AlbumRow("视频保存相册", "Movies", prefs.videoAlbum) { value -> update { it.copy(videoAlbum = value) } }
    }
}

@Composable
private fun AlbumRow(
    title: String,
    directory: String,
    value: String,
    onChange: (String) -> Unit,
) {
    var editing by remember { mutableStateOf(false) }
    var name by remember(value) { mutableStateOf(value) }
    SettingsNavigationRow(title, "$directory/$value", null, {
        name = value
        editing = true
    })
    if (editing) {
        val valid = name.isNotBlank() && normalizedAlbumName(name) == name.trim()
        AlertDialog(
            onDismissRequest = { editing = false },
            title = { Text(title) },
            text = {
                CapsuleTextField(
                    name,
                    { name = it },
                    label = "相册名称",
                    errorMessage = if (valid) null else "相册名称无效",
                )
            },
            confirmButton = {
                WeiboButton("保存", onClick = {
                    onChange(name.trim())
                    editing = false
                }, enabled = valid)
            },
            dismissButton = { WeiboButton("取消", { editing = false }, variant = WeiboButtonVariant.Ghost) },
        )
    }
}
