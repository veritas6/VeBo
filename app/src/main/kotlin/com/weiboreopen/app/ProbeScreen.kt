package com.weiboreopen.app

import androidx.annotation.OptIn
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.PlayerView
import com.weiboreopen.app.design.WeiboButton
import com.weiboreopen.app.design.WeiboButtonVariant
import com.weiboreopen.core.ProbeResult
import com.weiboreopen.core.ProbeState
import com.weiboreopen.core.SingleExoPlayerManager

private const val WIDESCREEN_RATIO = 16f / 9f

@Composable
internal fun ProbeScreen(
    state: M0State,
    model: WeiboAppViewModel,
    onLogin: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var confirmWrite by rememberSaveable { mutableStateOf(false) }
    Column(
        modifier.verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        ProbeControls(state, model, onLogin = onLogin, onWrite = {
            if (state.online) confirmWrite = true else model.writeProbes()
        })
        state.message?.let { Text(it, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        if (state.videos.isNotEmpty()) {
            VideoPanel(
                model.player,
                state.videos.size,
                { model.player.play(state.videos, it) },
            )
        }
        if (state.readResults.isNotEmpty()) ProbeResults("读接口", state.readResults)
        if (state.writeResults.isNotEmpty()) ProbeResults("可逆写接口", state.writeResults)
    }
    if (confirmWrite) {
        AlertDialog(
            onDismissRequest = { confirmWrite = false },
            title = { Text("测试线上收藏和点赞？") },
            text = { Text("会对关注流样本微博操作，并撤回新添加的收藏和点赞。原有收藏与点赞会跳过。") },
            confirmButton = {
                TextButton(onClick = {
                    confirmWrite = false
                    model.writeProbes()
                }) { Text("开始测试") }
            },
            dismissButton = { TextButton(onClick = { confirmWrite = false }) { Text("取消") } },
        )
    }
}

@Composable
private fun ProbeControls(
    state: M0State,
    model: WeiboAppViewModel,
    onLogin: () -> Unit,
    onWrite: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var statusId by rememberSaveable { mutableStateOf("") }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("数据来源", style = MaterialTheme.typography.titleMedium)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (state.hasFixtures) SourceChip("本地回环", !state.online, !state.busy) { model.setSource(false) }
            SourceChip("真实微博", state.online, !state.busy) { model.setSource(true) }
        }
        if (state.online) {
            OutlinedTextField(
                value = statusId,
                onValueChange = { statusId = it },
                label = { Text("指定微博 ID / mblogid（可选）") },
                modifier = Modifier.fillMaxWidth(),
                enabled = !state.busy,
                singleLine = true,
            )
        }
        val challenged = (state.readResults + state.writeResults).any { it.state == ProbeState.Challenge }
        val requiresLogin = state.online && !state.loggedIn
        val canRead = !requiresLogin && !challenged
        if (!canRead) {
            Button(onClick = onLogin, enabled = !state.busy) { Text(if (challenged) "重新验证" else "前往官方登录") }
        } else {
            Button(onClick = { model.readProbes(statusId) }, enabled = !state.busy) { Text("运行全部读探针") }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            WeiboButton(
                label = "仅验证频道流",
                onClick = { model.readProbes(channelOnly = true) },
                variant = WeiboButtonVariant.Tonal,
                enabled = canRead && !state.busy,
            )
            WeiboButton(
                label = "可逆写探针",
                onClick = onWrite,
                variant = WeiboButtonVariant.Tonal,
                enabled = !state.busy && !challenged && state.posts.isNotEmpty(),
            )
            WeiboButton(
                label = "导出脱敏样本",
                onClick = model::exportFixtures,
                variant = WeiboButtonVariant.Tonal,
                enabled = !state.busy && state.captureCount > 0,
            )
        }
        if (state.busy) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        Text("显示模式", style = MaterialTheme.typography.labelMedium)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Appearance.entries.forEach { mode ->
                SourceChip(mode.title, state.appearance == mode, true) { model.setAppearance(mode) }
            }
        }
    }
}

@Composable
private fun SourceChip(
    name: String,
    selected: Boolean,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    FilterChip(
        selected = selected,
        onClick = onClick,
        enabled = enabled,
        label = { Text(name) },
        modifier = modifier.sizeIn(minHeight = 48.dp),
    )
}

@OptIn(UnstableApi::class)
@Composable
internal fun VideoPanel(
    player: SingleExoPlayerManager,
    count: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val playback by player.evidence.collectAsState()
    Surface(
        modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.small,
        color = MaterialTheme.colorScheme.surfaceVariant,
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Media3 多视频验证", style = MaterialTheme.typography.titleMedium)
            AndroidView(
                factory = { context ->
                    PlayerView(context).apply {
                        useController = true
                        this.player = player.player
                        setShowBuffering(PlayerView.SHOW_BUFFERING_WHEN_PLAYING)
                    }
                },
                onRelease = { it.player = null },
                modifier = Modifier.fillMaxWidth().aspectRatio(WIDESCREEN_RATIO),
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                repeat(
                    count,
                ) { index -> SourceChip("视频 ${index + 1}", playback.clip == index, true) { onSelect(index) } }
            }
            val frame = playback.firstFrameMs
            val detail =
                when {
                    playback.failed -> "播放失败，请重新选择视频"
                    frame != null ->
                        "首帧 $frame ms · ${playback.width} × ${playback.height} · ${playback.decoder.orEmpty()}"
                    playback.clip >= 0 -> "等待首帧"
                    else -> "选择一段视频开始播放"
                }
            Text(detail, style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun ProbeResults(
    title: String,
    rows: List<ProbeResult>,
    modifier: Modifier = Modifier,
) {
    Column(modifier.fillMaxWidth()) {
        Text(title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(bottom = 6.dp))
        rows.forEach { item ->
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            ProbeRow(item)
        }
    }
}

@Composable
private fun ProbeRow(
    item: ProbeResult,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier.fillMaxWidth().padding(vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Column(Modifier.weight(1f)) {
            Text(item.endpoint, style = MaterialTheme.typography.labelMedium)
            if (item.detail.isNotEmpty()) {
                Text(
                    item.detail,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Box(contentAlignment = Alignment.TopEnd) {
            val color =
                when (item.state) {
                    ProbeState.Passed -> MaterialTheme.colorScheme.tertiary
                    ProbeState.Skipped -> MaterialTheme.colorScheme.onSurfaceVariant
                    else -> MaterialTheme.colorScheme.error
                }
            val http = item.status?.let { "$it · ${item.elapsedMs} ms" }
            val label =
                if (item.state == ProbeState.Passed && http != null) {
                    http
                } else {
                    listOfNotNull(item.state.label, http).joinToString(" · ")
                }
            Text(label, style = MaterialTheme.typography.bodySmall, color = color)
        }
    }
}
