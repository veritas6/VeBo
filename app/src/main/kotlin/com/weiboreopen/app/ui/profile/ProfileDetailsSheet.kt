package com.weiboreopen.app.ui.profile

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.weiboreopen.app.design.LocalWeiboColors
import com.weiboreopen.app.design.WeiboHairlineDivider
import com.weiboreopen.app.design.WeiboRadius
import com.weiboreopen.app.design.WeiboSheetDragHandle
import com.weiboreopen.app.design.WeiboSpacing
import com.weiboreopen.app.design.WeiboTypography
import com.weiboreopen.app.ui.components.SocialGlyph
import com.weiboreopen.app.ui.components.SocialIconButton
import com.weiboreopen.core.UserGender
import com.weiboreopen.core.UserProfileDetail

private const val MAX_SHEET_HEIGHT_FRACTION = 0.82f
private val DetailLabelWidth = 84.dp

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ProfileDetailsSheet(
    profile: UserProfileUi,
    details: ProfileDetailsUiState,
    onAction: (ProfileAction) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (!details.open) return
    val colors = LocalWeiboColors.current
    val maxHeight = (LocalConfiguration.current.screenHeightDp * MAX_SHEET_HEIGHT_FRACTION).dp
    ModalBottomSheet(
        onDismissRequest = { onAction(ProfileAction.DismissDetails) },
        modifier = modifier,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = colors.glassSheet,
        contentColor = colors.textPrimary,
        shape = RoundedCornerShape(topStart = WeiboRadius.sheet, topEnd = WeiboRadius.sheet),
        dragHandle = { WeiboSheetDragHandle() },
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().heightIn(max = maxHeight),
        ) {
            ProfileDetailsSheetHeader { onAction(ProfileAction.DismissDetails) }
            Column(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = WeiboSpacing.xLarge)
                        .padding(bottom = WeiboSpacing.xLarge),
                verticalArrangement = Arrangement.spacedBy(WeiboSpacing.medium),
            ) {
                DetailEntriesList(basicEntries(profile, details.detail))
                ExtendedDetailsSection(details, onAction)
            }
        }
    }
}

@Composable
private fun ProfileDetailsSheetHeader(onDismiss: () -> Unit) {
    val colors = LocalWeiboColors.current
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(start = WeiboSpacing.xLarge, end = WeiboSpacing.small, bottom = WeiboSpacing.xSmall),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            "更多资料",
            style = WeiboTypography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
            color = colors.textPrimary,
            modifier = Modifier.semantics { heading() },
        )
        SocialIconButton(SocialGlyph.Close, onDismiss, label = "关闭", tint = colors.textSecondary)
    }
}

@Composable
private fun ExtendedDetailsSection(
    details: ProfileDetailsUiState,
    onAction: (ProfileAction) -> Unit,
) {
    when {
        details.loading -> DetailLoadingBanner()
        details.error != null -> DetailRetryBanner(details.error) { onAction(ProfileAction.RetryDetails) }
        details.detail != null -> {
            val detail = details.detail
            val accountRows = accountEntries(detail)
            if (accountRows.isNotEmpty()) DetailSection("账号资料", accountRows)
            val backgroundRows = backgroundEntries(detail)
            if (backgroundRows.isNotEmpty()) DetailSection("教育与职业", backgroundRows)
        }
    }
}

@Composable
private fun DetailLoadingBanner() {
    val colors = LocalWeiboColors.current
    Box(
        modifier =
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(WeiboRadius.panel))
                .background(colors.surfaceElevated)
                .padding(WeiboSpacing.large),
    ) {
        Text("正在加载更多资料…", style = WeiboTypography.bodySecondary, color = colors.textSecondary)
    }
}

@Composable
private fun DetailRetryBanner(
    error: String,
    onRetry: () -> Unit,
) {
    val colors = LocalWeiboColors.current
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(WeiboRadius.panel))
                .background(colors.surfaceElevated)
                .padding(start = WeiboSpacing.large, end = WeiboSpacing.small, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(error, Modifier.weight(1f), style = WeiboTypography.bodySecondary, color = colors.textSecondary)
        Box(
            modifier =
                Modifier
                    .heightIn(min = WeiboSpacing.minTouchTarget)
                    .clip(RoundedCornerShape(WeiboRadius.control))
                    .clickable(role = Role.Button, onClick = onRetry)
                    .padding(horizontal = WeiboSpacing.medium),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                "重试",
                style = WeiboTypography.labelMedium.copy(fontWeight = FontWeight.Medium),
                color = colors.accent,
            )
        }
    }
}

@Composable
private fun DetailSection(
    title: String,
    entries: List<Pair<String, String>>,
) {
    val colors = LocalWeiboColors.current
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(WeiboSpacing.medium),
    ) {
        WeiboHairlineDivider()
        Text(
            title,
            style = WeiboTypography.bodyPrimary.copy(fontWeight = FontWeight.SemiBold),
            color = colors.textPrimary,
            modifier = Modifier.padding(top = 2.dp).semantics { heading() },
        )
        DetailEntriesList(entries)
    }
}

@Composable
private fun DetailEntriesList(entries: List<Pair<String, String>>) {
    val colors = LocalWeiboColors.current
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        entries.forEach { (label, value) ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(WeiboSpacing.medium),
                verticalAlignment = Alignment.Top,
            ) {
                Text(
                    label,
                    modifier = Modifier.width(DetailLabelWidth),
                    style = WeiboTypography.bodySecondary,
                    color = colors.textSecondary,
                )
                Text(
                    value,
                    modifier = Modifier.weight(1f),
                    style = WeiboTypography.bodySecondary,
                    color = colors.textPrimary,
                )
            }
        }
    }
}

private fun basicEntries(
    profile: UserProfileUi,
    detail: UserProfileDetail?,
): List<Pair<String, String>> =
    buildList {
        if (profile.name.isNotBlank()) add("昵称" to profile.name)
        profile.remark
            ?.trim()
            ?.takeIf(String::isNotEmpty)
            ?.let { add("备注" to it) }
        val verifiedReason =
            preferLonger(profile.verifiedReason, detail?.verifiedReason)
        verifiedReason?.let { add("认证" to it) }
        val bio = preferLonger(profile.bio, detail?.description)
        bio?.let { add("简介" to it) }
        val gender = if (profile.gender != UserGender.Unknown) profile.gender else detail?.gender ?: UserGender.Unknown
        when (gender) {
            UserGender.Male -> add("性别" to "男")
            UserGender.Female -> add("性别" to "女")
            UserGender.Unknown -> Unit
        }
        val location =
            profile.location?.trim()?.takeIf(String::isNotEmpty)
                ?: detail?.location?.trim()?.takeIf(String::isNotEmpty)
        location?.let { add("所在地" to it) }
    }

private fun accountEntries(detail: UserProfileDetail): List<Pair<String, String>> =
    buildList {
        detail.createdAt
            ?.trim()
            ?.takeIf(String::isNotEmpty)
            ?.let { add("注册时间" to it) }
        detail.birthday
            ?.trim()
            ?.takeIf(String::isNotEmpty)
            ?.let { add("生日" to it) }
        detail.ipLocation
            ?.trim()
            ?.takeIf(String::isNotEmpty)
            ?.let { add("IP属地" to it) }
    }

private fun backgroundEntries(detail: UserProfileDetail): List<Pair<String, String>> =
    buildList {
        detail.education
            ?.trim()
            ?.takeIf(String::isNotEmpty)
            ?.let { add("教育" to it) }
        detail.career
            ?.trim()
            ?.takeIf(String::isNotEmpty)
            ?.let { add("职业" to it) }
        detail.website
            ?.trim()
            ?.takeIf(String::isNotEmpty)
            ?.let { add("个人网站" to it) }
    }

private fun preferLonger(
    primary: String?,
    secondary: String?,
): String? {
    val first = primary?.trim()?.takeIf(String::isNotEmpty)
    val second = secondary?.trim()?.takeIf(String::isNotEmpty)
    return when {
        first == null -> second
        second == null -> first
        second.length > first.length -> second
        else -> first
    }
}
