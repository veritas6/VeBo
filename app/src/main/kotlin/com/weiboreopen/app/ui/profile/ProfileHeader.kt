package com.weiboreopen.app.ui.profile

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.ImageLoader
import coil3.compose.AsyncImage
import com.weiboreopen.app.ProfileBlockConfirmDialog
import com.weiboreopen.app.design.LocalReaderStyle
import com.weiboreopen.app.design.LocalWeiboColors
import com.weiboreopen.app.design.TactileCounter
import com.weiboreopen.app.design.WeiboButton
import com.weiboreopen.app.design.WeiboButtonVariant
import com.weiboreopen.app.design.WeiboDropdownMenu
import com.weiboreopen.app.design.WeiboRadius
import com.weiboreopen.app.design.WeiboSpacing
import com.weiboreopen.app.design.WeiboTypography
import com.weiboreopen.app.design.pressScaleClickable
import com.weiboreopen.app.ui.components.SocialGlyph
import com.weiboreopen.app.ui.components.SocialIcon
import com.weiboreopen.app.ui.components.VerifiedBadge
import com.weiboreopen.app.ui.components.WeiboSingleLineText
import com.weiboreopen.app.ui.components.currentAvatarShape
import com.weiboreopen.app.ui.components.rememberAvatarRequest
import com.weiboreopen.core.UserGender

private val ProfileBannerStartLight = Color(0xFFEAF1F8)
private val ProfileBannerMidLight = Color(0xFFF2F6FA)
private val ProfileBannerEndLight = Color(0xFFE4EEF8)
private val ProfileBannerStartDark = Color(0xFF171D26)
private val ProfileBannerMidDark = Color(0xFF1C232E)
private val ProfileBannerEndDark = Color(0xFF141B24)
private val ProfileBannerHeight = 84.dp
private val ProfileHeaderActionSize = 36.dp
private val ProfileActionTouchTarget = 48.dp
private const val MAX_HEADER_LINES = 2

@Composable
internal fun ProfileHeader(
    profile: UserProfileUi,
    state: ProfileUiState,
    onAction: (ProfileAction) -> Unit,
    imageLoader: ImageLoader,
    modifier: Modifier = Modifier,
) {
    val colors = LocalWeiboColors.current
    Box(modifier.fillMaxWidth().background(colors.surface)) {
        ProfileCoverBanner(profile.coverUrl, imageLoader)
        Column(
            Modifier
                .fillMaxWidth()
                .padding(top = 52.dp)
                .padding(horizontal = WeiboSpacing.large)
                .padding(bottom = WeiboSpacing.small),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Bottom,
            ) {
                ProfileAvatar(profile, imageLoader)
                if (!profile.isSelf) {
                    ProfileHeaderAction(profile, state, onAction, Modifier.padding(top = 32.dp))
                }
            }
            ProfileIdentityBlock(profile)
            ProfileMetaRow(profile, onAction)
            ProfileStatistics(profile, onAction)
        }
    }
}

@Composable
private fun ProfileCoverBanner(
    coverUrl: String?,
    imageLoader: ImageLoader,
) {
    val colors = LocalWeiboColors.current
    val bannerColors =
        if (colors.isDark) {
            listOf(ProfileBannerStartDark, ProfileBannerMidDark, ProfileBannerEndDark)
        } else {
            listOf(ProfileBannerStartLight, ProfileBannerMidLight, ProfileBannerEndLight)
        }
    Box(
        Modifier
            .fillMaxWidth()
            .height(ProfileBannerHeight)
            .background(Brush.linearGradient(bannerColors)),
    ) {
        if (!coverUrl.isNullOrBlank()) {
            AsyncImage(
                model = coverUrl,
                imageLoader = imageLoader,
                contentDescription = null,
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop,
            )
        }
    }
}

@Composable
private fun ProfileIdentityBlock(profile: UserProfileUi) {
    val colors = LocalWeiboColors.current
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            WeiboSingleLineText(
                profile.name,
                modifier = Modifier.weight(1f, fill = false).semantics { heading() },
                style = WeiboTypography.titleLarge.copy(fontWeight = FontWeight.SemiBold),
                color = colors.textPrimary,
            )
            VerifiedBadge(profile.verified, verificationType = profile.verificationType)
            ProfileGenderIcon(profile.gender)
            profile.relationshipLabel?.let { label ->
                Text(
                    label,
                    modifier =
                        Modifier
                            .background(colors.surfaceElevated, RoundedCornerShape(WeiboRadius.capsule))
                            .padding(horizontal = 8.dp, vertical = 2.dp),
                    style = WeiboTypography.caption,
                    color = colors.textSecondary,
                    maxLines = 1,
                )
            }
        }
        profile.verifiedReason?.takeIf(String::isNotBlank)?.let {
            Text(
                it,
                style = WeiboTypography.labelMedium,
                color = colors.textSecondary,
                maxLines = MAX_HEADER_LINES,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (profile.bio.isNotBlank()) {
            Text(
                profile.bio,
                style = WeiboTypography.bodySecondary,
                color = colors.textPrimary,
                maxLines = MAX_HEADER_LINES,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun ProfileGenderIcon(gender: UserGender) {
    val glyph =
        when (gender) {
            UserGender.Male -> SocialGlyph.GenderMale
            UserGender.Female -> SocialGlyph.GenderFemale
            UserGender.Unknown -> return
        }
    SocialIcon(
        glyph = glyph,
        color = LocalWeiboColors.current.textSecondary,
        modifier = Modifier.size(16.dp).semantics { contentDescription = glyph.label },
    )
}

@Composable
private fun ProfileMetaRow(
    profile: UserProfileUi,
    onAction: (ProfileAction) -> Unit,
) {
    val colors = LocalWeiboColors.current
    val location = profile.location?.trim().orEmpty()
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (location.isNotEmpty()) {
            Row(
                modifier = Modifier.weight(1f, fill = false),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                SocialIcon(SocialGlyph.LocationPin, colors.textSecondary, Modifier.size(16.dp))
                WeiboSingleLineText(location, style = WeiboTypography.bodySecondary, color = colors.textSecondary)
            }
        }
        Spacer(Modifier.weight(1f))
        Row(
            modifier =
                Modifier
                    .heightIn(min = ProfileActionTouchTarget)
                    .clip(RoundedCornerShape(WeiboRadius.control))
                    .clickable(role = Role.Button, onClick = { onAction(ProfileAction.OpenDetails) })
                    .padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text("更多资料", style = WeiboTypography.labelMedium, color = colors.textSecondary)
            SocialIcon(SocialGlyph.ChevronRight, colors.textSecondary, Modifier.size(16.dp))
        }
    }
}

@Composable
private fun ProfileStatistics(
    profile: UserProfileUi,
    onAction: (ProfileAction) -> Unit,
) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        ProfileCount("关注", profile.followingCount) { onAction(ProfileAction.OpenFollowing(profile.id)) }
        ProfileCount("粉丝", profile.followersCount) { onAction(ProfileAction.OpenFollowers(profile.id)) }
        ProfileCount("微博", profile.postsCount) { onAction(ProfileAction.SelectTab(ProfileTab.Posts)) }
    }
}

@Composable
private fun ProfileHeaderAction(
    profile: UserProfileUi,
    state: ProfileUiState,
    onAction: (ProfileAction) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (state.isBlocked) {
        ProfileBlockedAction(profile, state.updatingBlock, onAction, modifier)
    } else {
        ProfileUnblockedActions(profile, state, onAction, modifier)
    }
}

@Composable
private fun ProfileUnblockedActions(
    profile: UserProfileUi,
    state: ProfileUiState,
    onAction: (ProfileAction) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalWeiboColors.current
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier =
                Modifier
                    .size(ProfileActionTouchTarget)
                    .clip(CircleShape)
                    .pressScaleClickable(
                        onClick = { onAction(ProfileAction.OpenDirectMessage(profile)) },
                        role = Role.Button,
                    ).semantics { contentDescription = "私信" },
            contentAlignment = Alignment.Center,
        ) {
            Box(
                modifier =
                    Modifier
                        .size(ProfileHeaderActionSize)
                        .clip(CircleShape)
                        .background(colors.surfaceElevated),
                contentAlignment = Alignment.Center,
            ) {
                SocialIcon(SocialGlyph.Mail, colors.textPrimary, Modifier.size(18.dp))
            }
        }
        val following = profile.isFollowing ?: return
        if (!following) {
            WeiboButton(
                label = "关注",
                onClick = { onAction(ProfileAction.SetFollowing(profile.id, true)) },
                modifier = Modifier.heightIn(min = ProfileActionTouchTarget),
                variant = WeiboButtonVariant.Primary,
                enabled = !state.updatingFollow,
            )
        } else {
            FollowingActionMenuButton(profile.id, state.isSpecialFollow, state.updatingFollow, onAction)
        }
    }
}

@Composable
private fun ProfileBlockedAction(
    profile: UserProfileUi,
    updatingBlock: Boolean,
    onAction: (ProfileAction) -> Unit,
    modifier: Modifier = Modifier,
) {
    var confirmingUnblock by remember(profile.id) { mutableStateOf(false) }
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        WeiboButton(
            label = "解除黑名单",
            onClick = { confirmingUnblock = true },
            modifier = Modifier.heightIn(min = ProfileActionTouchTarget),
            variant = WeiboButtonVariant.Tonal,
            enabled = !updatingBlock,
        )
    }
    if (confirmingUnblock) {
        ProfileBlockConfirmDialog(
            displayName = profile.name,
            blocking = false,
            onDismiss = { confirmingUnblock = false },
            onConfirm = {
                confirmingUnblock = false
                onAction(ProfileAction.SetBlocked(profile.id, false))
            },
        )
    }
}

@Composable
private fun FollowingActionMenuButton(
    userId: String,
    isSpecialFollow: Boolean,
    updatingFollow: Boolean,
    onAction: (ProfileAction) -> Unit,
) {
    val colors = LocalWeiboColors.current
    var menuOpen by remember(userId) { mutableStateOf(false) }
    val label = if (isSpecialFollow) "特别关注" else "已关注"
    Box {
        Box(
            modifier =
                Modifier
                    .heightIn(min = ProfileActionTouchTarget)
                    .clip(CircleShape)
                    .pressScaleClickable(
                        onClick = { menuOpen = true },
                        enabled = !updatingFollow,
                        role = Role.Button,
                    ),
            contentAlignment = Alignment.Center,
        ) {
            Row(
                modifier =
                    Modifier
                        .heightIn(min = ProfileHeaderActionSize)
                        .clip(CircleShape)
                        .background(colors.surfaceElevated)
                        .padding(start = 14.dp, end = 10.dp, top = 6.dp, bottom = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    label,
                    style = WeiboTypography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = if (updatingFollow) colors.textSecondary else colors.textPrimary,
                )
                SocialIcon(SocialGlyph.ChevronDown, colors.textSecondary, Modifier.size(16.dp))
            }
        }
        WeiboDropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
            DropdownMenuItem(
                text = { Text(if (isSpecialFollow) "取消特别关注" else "设为特别关注", color = colors.textPrimary) },
                onClick = {
                    menuOpen = false
                    onAction(ProfileAction.ToggleSpecialFollow(userId, !isSpecialFollow))
                },
            )
            DropdownMenuItem(
                text = { Text("取消关注", color = colors.danger) },
                onClick = {
                    menuOpen = false
                    onAction(ProfileAction.SetFollowing(userId, false))
                },
            )
        }
    }
}

@Composable
private fun ProfileCount(
    label: String,
    count: Long?,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val colors = LocalWeiboColors.current
    Row(
        modifier
            .heightIn(min = ProfileActionTouchTarget)
            .clip(RoundedCornerShape(WeiboRadius.control))
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 2.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val style = WeiboTypography.titleMedium.copy(fontWeight = FontWeight.SemiBold, fontFeatureSettings = "tnum")
        if (count == null) {
            Text("—", style = style, color = colors.textPrimary)
        } else {
            TactileCounter(count, style = style, color = colors.textPrimary)
        }
        Text(label, style = WeiboTypography.bodySecondary, color = colors.textSecondary)
    }
}

@Composable
private fun ProfileAvatar(
    profile: UserProfileUi,
    imageLoader: ImageLoader,
    modifier: Modifier = Modifier,
) {
    val colors = LocalWeiboColors.current
    val initial =
        remember(profile.name) {
            profile.name
                .takeIf(String::isNotBlank)
                ?.let { String(Character.toChars(it.codePointAt(0))) }
                .orEmpty()
        }
    val shape = currentAvatarShape()
    Box(
        modifier =
            modifier
                .size(68.dp)
                .border(3.dp, colors.surface, shape)
                .padding(3.dp)
                .clip(shape)
                .background(colors.surfaceElevated),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            initial,
            style = WeiboTypography.titleLarge,
            color = colors.textSecondary,
            modifier = Modifier.semantics { hideFromAccessibility() },
        )
        if (LocalReaderStyle.current.mediaReading.showAvatars && !profile.avatarUrl.isNullOrBlank()) {
            AsyncImage(
                model = rememberAvatarRequest(profile.avatarUrl),
                imageLoader = imageLoader,
                contentDescription = null,
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop,
            )
        }
    }
}
