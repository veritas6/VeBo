package com.weiboreopen.app.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.weiboreopen.app.design.LocalWeiboColors
import com.weiboreopen.app.design.WeiboAdaptiveContainer
import com.weiboreopen.app.design.WeiboButton
import com.weiboreopen.app.design.WeiboButtonVariant
import com.weiboreopen.app.design.WeiboDestructiveDialog
import com.weiboreopen.app.design.WeiboEmptyState
import com.weiboreopen.app.design.WeiboHairlineDivider
import com.weiboreopen.app.design.WeiboSpacing
import com.weiboreopen.app.design.WeiboTypography
import com.weiboreopen.app.ui.components.AuthorAvatar
import com.weiboreopen.app.ui.components.SocialGlyph
import com.weiboreopen.app.ui.components.SocialIcon
import com.weiboreopen.app.ui.components.VerifiedBadge
import com.weiboreopen.core.BrowseHistoryItem
import com.weiboreopen.core.RichText
import com.weiboreopen.core.Status
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

private const val FALLBACK_BODY_LINES = 6

@Composable
fun BrowseHistoryScreen(
    items: List<BrowseHistoryItem>,
    onOpenStatus: (Status) -> Unit,
    onDeleteItem: (String) -> Unit,
    onClearAll: () -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    BrowseHistoryContent(
        items = items,
        onDeleteItem = onDeleteItem,
        onClearAll = onClearAll,
        onBack = onBack,
        modifier = modifier,
    ) { item, header ->
        BrowseHistoryFallbackCard(item.status, { onOpenStatus(item.status) }, header)
    }
}

@Composable
internal fun BrowseHistoryContent(
    items: List<BrowseHistoryItem>,
    onDeleteItem: (String) -> Unit,
    onClearAll: () -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    renderStatus: @Composable (BrowseHistoryItem, @Composable () -> Unit) -> Unit,
) {
    var clear by rememberSaveable { mutableStateOf(false) }
    var pendingDelete by rememberSaveable { mutableStateOf<String?>(null) }
    WeiboAdaptiveContainer(modifier.fillMaxSize().background(LocalWeiboColors.current.background)) {
        Column(Modifier.fillMaxSize()) {
            SettingsTopBar("浏览历史", onBack, count = items.size) {
                if (items.isNotEmpty()) {
                    WeiboButton("清空", { clear = true }, Modifier.heightIn(min = 48.dp), WeiboButtonVariant.DangerGhost)
                }
            }
            if (items.isEmpty()) WeiboEmptyState("看过的微博会按时间留在这里，方便随时找回")
            LazyColumn(
                Modifier.weight(1f),
                contentPadding = PaddingValues(bottom = WeiboSpacing.large),
            ) {
                items(items, key = { "history:${it.status.id}" }, contentType = { "history-row" }) { item ->
                    renderStatus(item) {
                        BrowseHistoryMetaStrip(item.viewedAtMs) { pendingDelete = item.status.id }
                    }
                }
            }
        }
    }
    if (clear) {
        WeiboDestructiveDialog("清空浏览历史？", "将删除本机全部浏览记录，不影响微博。", "清空", { clear = false }, {
            clear = false
            onClearAll()
        })
    }
    pendingDelete?.let { id ->
        WeiboDestructiveDialog("删除这条浏览记录？", "仅移除本地浏览记录，不影响微博。", "删除", { pendingDelete = null }, {
            pendingDelete = null
            onDeleteItem(id)
        })
    }
}

@Composable
private fun BrowseHistoryMetaStrip(
    viewedAtMs: Long,
    onDelete: () -> Unit,
) {
    val colors = LocalWeiboColors.current
    Row(
        Modifier
            .fillMaxWidth()
            .padding(start = 14.dp, end = 4.dp, top = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(Modifier.width(40.dp), contentAlignment = Alignment.CenterEnd) {
            SocialIcon(SocialGlyph.History, colors.textTertiary, Modifier.size(13.dp))
        }
        Text(
            "浏览于 ${viewedTime(viewedAtMs)}",
            Modifier.weight(1f),
            style = WeiboTypography.tabularCaption,
            color = colors.textTertiary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Box(
            Modifier
                .sizeIn(minWidth = 48.dp, minHeight = 36.dp)
                .clickable(
                    role = Role.Button,
                    onClickLabel = "移除此条浏览记录",
                    onClick = onDelete,
                ).semantics { contentDescription = "移除此条浏览记录" },
            contentAlignment = Alignment.Center,
        ) {
            SocialIcon(SocialGlyph.Close, colors.textTertiary, Modifier.size(15.dp))
        }
    }
}

@Composable
internal fun BrowseHistoryFallbackCard(
    status: Status,
    onOpen: () -> Unit,
    header: @Composable () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalWeiboColors.current
    val excerpt by produceState("", status.text, status.textIsRaw) {
        value = withContext(Dispatchers.Default) { RichText.plainText(status.text, status.textIsRaw) }
    }
    Column(modifier.fillMaxWidth().background(colors.surface)) {
        header()
        Row(
            Modifier
                .fillMaxWidth()
                .clickable(onClickLabel = "打开微博正文", onClick = onOpen)
                .padding(start = 14.dp, end = 16.dp, top = 2.dp, bottom = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.Top,
        ) {
            AuthorAvatar(status.author, 40.dp, Modifier.padding(top = 2.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        status.author.name,
                        Modifier.weight(1f, fill = false),
                        style = WeiboTypography.bodyPrimary.copy(fontWeight = FontWeight.Bold),
                        color = colors.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    VerifiedBadge(status.author.verified, verificationType = status.author.verificationType)
                }
                Text(
                    excerpt.ifBlank { "查看微博" },
                    style = WeiboTypography.bodyPrimary,
                    color = colors.textPrimary,
                    maxLines = FALLBACK_BODY_LINES,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        WeiboHairlineDivider()
    }
}

private val sameYearFormat = DateTimeFormatter.ofPattern("MM-dd HH:mm")
private val fullDateFormat = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")

private fun viewedTime(epochMs: Long): String {
    val zone = ZoneId.systemDefault()
    val viewed = Instant.ofEpochMilli(epochMs).atZone(zone)
    val currentYear = ZonedDateTime.now(zone).year
    val formatter = if (viewed.year == currentYear) sameYearFormat else fullDateFormat
    return formatter.format(viewed)
}
