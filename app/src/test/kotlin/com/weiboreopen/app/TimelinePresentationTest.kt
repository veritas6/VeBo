package com.weiboreopen.app

import com.weiboreopen.core.FeedGroup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TimelinePresentationTest {
    @Test
    fun groupTabsReserveAllFollowedAndDeduplicateIdsAndNormalizedTitles() {
        val groups =
            listOf(
                FeedGroup("home", "　全部 关注　", type = "9"),
                FeedGroup("favorite", "特别关注", type = "9"),
                FeedGroup("favorite ", "重复 ID", type = "20"),
                FeedGroup("other", " 特别关注　", type = "10"),
                FeedGroup("tech", "Ｄｅｖ", type = "20"),
                FeedGroup("duplicate", "dev", type = "20"),
                FeedGroup("", "无 ID", type = "20"),
                FeedGroup("hidden", "不显示", type = "1"),
                FeedGroup("channel", "非好友频道", type = "8888"),
                FeedGroup("unknown", "未知分组"),
                FeedGroup("system", "好友圈", type = "10"),
                FeedGroup("group-chat", "群微博", type = "10"),
                FeedGroup("supertopic", "超话社区", type = "20", isCustom = false),
                FeedGroup("110002041653773", "最新微博", type = "20", isCustom = false),
                FeedGroup("110009999999999", "最新动态别名", type = "20", isCustom = false),
                FeedGroup("110012041653773", "原创", type = "20", isCustom = false),
                FeedGroup("110022041653773", "视频", type = "20", isCustom = false),
                FeedGroup("100092041653773", "互相关注", type = "9", isCustom = false),
            )

        assertEquals(
            listOf("favorite", "tech", "system", "110012041653773", "110022041653773", "100092041653773"),
            visibleTimelineGroups(groups).map(FeedGroup::id),
        )
    }

    @Test
    fun stripsRepeatedRegionPrefixesAndKeepsPlainLocations() {
        assertEquals("测试地区", normalizeRegion(" 来自发布于： 测试地区 "))
        assertEquals("测试地区", normalizeRegion("测试地区"))
        assertNull(normalizeRegion("发布于"))
    }
}
