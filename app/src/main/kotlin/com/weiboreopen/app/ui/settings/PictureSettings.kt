package com.weiboreopen.app.ui.settings

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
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
import com.weiboreopen.core.LongImageMediaMode
import com.weiboreopen.core.PictureReadingPreferences
import com.weiboreopen.core.engine.normalizedAlbumName

@Composable
internal fun PictureSettings(
    prefs: PictureReadingPreferences,
    update: ((PictureReadingPreferences) -> PictureReadingPreferences) -> Unit,
) {
    SettingsSection("图片与保存") {
        ReadingSwitch("优先加载小图", prefs.preferSmallImages) { value -> update { it.copy(preferSmallImages = value) } }
        SettingsNote("列表使用服务端提供的小图，打开大图仍优先高清；缺少小图时回退。")
        WeiboHairlineDivider()
        ReadingSwitch("列表自动播放动图", prefs.animateFeedImages) { value -> update { it.copy(animateFeedImages = value) } }
        WeiboHairlineDivider()
        ReadingSwitch("时间线停稳再加载图片", prefs.loadImagesWhenIdle) { value ->
            update { it.copy(loadImagesWhenIdle = value) }
        }
        SettingsNote("仅延迟新出现的媒体缩略图，已加载图片保持显示；视频仍需手动播放。")
        WeiboHairlineDivider()
        ReadingSwitch("默认保存原图", prefs.saveOriginal) { value -> update { it.copy(saveOriginal = value) } }
        SettingsNote("关闭后优先保存已有的小图地址，无小图则保存当前可用图片。")
        WeiboHairlineDivider()
        PreferenceLabel("保存长图图片方式")
        MagneticSegmentedControl(
            labels = LongImageMediaMode.entries.map { it.label },
            selectedIndex = prefs.longImageMediaMode.ordinal,
            onSelect = { index -> update { it.copy(longImageMediaMode = LongImageMediaMode.entries[index]) } },
        )
        SettingsNote("缩略图：按九宫格缩略图紧凑排布全部图片；展开图片：按原图比例逐张纵向完整展开。")
        WeiboHairlineDivider()
        ReadingSwitch("压缩上传的 JPEG 图片", prefs.compressJpegUploads) { value ->
            update { it.copy(compressJpegUploads = value) }
        }
        SettingsNote("仅 JPEG 压缩至最长边 2048 像素，保留动图与其他格式原文件。")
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
                OutlinedTextField(
                    name,
                    { name = it },
                    singleLine = true,
                    label = { Text("相册名称") },
                    isError = !valid,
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
