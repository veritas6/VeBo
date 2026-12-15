package com.weiboreopen.core.engine

import androidx.compose.runtime.Immutable
import com.weiboreopen.core.AdSignals
import com.weiboreopen.core.PostMedia
import com.weiboreopen.core.Status
import com.weiboreopen.core.TimelineContentFilter
import kotlinx.serialization.Serializable

@Immutable
@Serializable
enum class MuteRuleType { KEYWORD, USER_ID, USER_NAME, TOPIC, SOURCE, BLOCKED_USER }

@Immutable
@Serializable
data class MuteRule(
    val id: String,
    val type: MuteRuleType,
    val pattern: String,
    val enabled: Boolean = true,
    val createdAtMs: Long = 0L,
)

@Immutable
sealed interface FilterDecision {
    data object Keep : FilterDecision

    @Immutable
    data class Filtered(
        val reason: String,
        val isAd: Boolean,
        val matchedRuleId: String? = null,
    ) : FilterDecision
}

@Immutable
data class FilteredFeedResult(
    val visiblePosts: List<Status>,
    val adBlockedCount: Int,
    val ruleBlockedCount: Int,
)

object ContentFilterEngine {
    fun evaluate(
        status: Status,
        rules: List<MuteRule>,
        hiddenStatusIds: Set<String> = emptySet(),
        filterAds: Boolean = true,
        contentFilter: TimelineContentFilter = TimelineContentFilter.All,
        hideRecentLikes: Boolean = false,
    ): FilterDecision =
        evaluateActiveRules(status, activeRules(rules), hiddenStatusIds, filterAds, contentFilter, hideRecentLikes)

    /** The local-visibility count includes posts hidden by the caller's undoable action. */
    fun filterFeed(
        posts: List<Status>,
        rules: List<MuteRule>,
        hiddenIds: Set<String> = emptySet(),
        filterAds: Boolean = true,
        contentFilter: TimelineContentFilter = TimelineContentFilter.All,
        hideRecentLikes: Boolean = false,
    ): FilteredFeedResult {
        val active = activeRules(rules)
        val visible = mutableListOf<Status>()
        var ads = 0
        var local = 0
        for (post in posts) {
            when (
                val decision =
                    evaluateActiveRules(
                        post,
                        active,
                        hiddenIds,
                        filterAds,
                        contentFilter,
                        hideRecentLikes,
                    )
            ) {
                FilterDecision.Keep -> visible += post
                is FilterDecision.Filtered -> if (decision.isAd) ads++ else local++
            }
        }
        return FilteredFeedResult(visible.toList(), ads, local)
    }

    private fun evaluateActiveRules(
        status: Status,
        rules: List<MuteRule>,
        hiddenIds: Set<String>,
        filterAds: Boolean,
        contentFilter: TimelineContentFilter,
        hideRecentLikes: Boolean,
    ): FilterDecision {
        val chain = generateSequence(status) { it.repost }
        return when {
            filterAds && chain.any { it.details.ads.isPromotion() } -> FilterDecision.Filtered("广告", isAd = true)
            status.id in hiddenIds -> FilterDecision.Filtered("已隐藏", isAd = false)
            hideRecentLikes && chain.any { it.details.ads.isRecentLike() } ->
                FilterDecision.Filtered("近期点赞或打赏", isAd = false)
            !contentFilter.accepts(status) -> FilterDecision.Filtered("内容类型", isAd = false)
            else -> {
                val matched = rules.firstOrNull { rule -> chain.any { rule.matches(it) } }
                matched?.let { FilterDecision.Filtered("已屏蔽", isAd = false, matchedRuleId = it.id) }
                    ?: FilterDecision.Keep
            }
        }
    }

    private fun activeRules(rules: List<MuteRule>): List<MuteRule> =
        rules.mapNotNull { rule ->
            val trimmed = rule.pattern.trim()
            val pattern = if (rule.type == MuteRuleType.TOPIC) trimmed.removeSurrounding("#").trim() else trimmed
            rule.copy(pattern = pattern).takeIf { it.enabled && pattern.isNotEmpty() }
        }
}

private val promotionTitles = listOf("广告", "推广", "热门内容", "推荐", "大家正在看", "赞助")
private val topic = Regex("#([^#\r\n]+)#")

private fun AdSignals.isPromotion(): Boolean =
    isAd || type == 1 || (state ?: 0) != 0 || promotionTitles.any { title?.contains(it, ignoreCase = true) == true }

private fun MuteRule.matches(status: Status): Boolean =
    when (type) {
        MuteRuleType.KEYWORD -> status.text.contains(pattern, ignoreCase = true)
        MuteRuleType.USER_ID, MuteRuleType.BLOCKED_USER -> status.author.id.equals(pattern, ignoreCase = true)
        MuteRuleType.SOURCE -> status.sourceLabel?.contains(pattern, ignoreCase = true) == true
        MuteRuleType.USER_NAME -> status.author.name.equals(pattern, ignoreCase = true)
        MuteRuleType.TOPIC ->
            topic.findAll(status.text).any { it.groupValues[1].trim().equals(pattern, ignoreCase = true) }
    }

private val recentLikeTitles = listOf("赞过", "打赏", "最近赞")

private fun AdSignals.isRecentLike(): Boolean = recentLikeTitles.any { title?.contains(it, ignoreCase = true) == true }

private fun TimelineContentFilter.accepts(status: Status): Boolean =
    when (this) {
        TimelineContentFilter.All -> true
        TimelineContentFilter.OriginalOnly -> status.repost == null
        TimelineContentFilter.ImagesOnly ->
            generateSequence(status) { it.repost }.any { post ->
                post.media.any { it is PostMedia.Picture }
            }
        TimelineContentFilter.VideosOnly ->
            generateSequence(status) { it.repost }.any { post ->
                post.media.any { it is PostMedia.Video }
            }
    }
