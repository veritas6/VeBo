package com.weiboreopen.core

import com.weiboreopen.core.engine.ContentFilterEngine
import com.weiboreopen.core.engine.DlnaDevice
import com.weiboreopen.core.engine.DlnaProtocol
import com.weiboreopen.core.engine.FeedReadAnchor
import com.weiboreopen.core.engine.FeedSortOrder
import com.weiboreopen.core.engine.FilterDecision
import com.weiboreopen.core.engine.MuteRule
import com.weiboreopen.core.engine.MuteRuleBackup
import com.weiboreopen.core.engine.MuteRuleType
import com.weiboreopen.core.engine.ReverseTimelineEngine
import com.weiboreopen.core.engine.TimelineEntry
import com.weiboreopen.core.engine.TimelineGap
import com.weiboreopen.core.engine.compareStatusIds
import com.weiboreopen.core.engine.isPrivateDevice
import com.weiboreopen.testing.Shrinkers
import com.weiboreopen.testing.forAll
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl.Companion.toHttpUrl
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import kotlin.math.sign
import kotlin.random.Random

class TimelineAndStatePropertyTest {
    private val engine = ReverseTimelineEngine(FEED)
    private val template = requireNotNull(WeiboPayloads().status(Json.parseToJsonElement("""{"id":"1"}""")))

    @Test
    fun `BUG-042 numeric legacy and overflowing identifiers form a transitive total preorder`() {
        forAll("BUG-042 comparator", ORDER_SEED, generate = { Triple(it.id(), it.id(), it.id()) }) { (a, b, c) ->
            val ab = compareStatusIds(a, b).sign
            val bc = compareStatusIds(b, c).sign
            val ac = compareStatusIds(a, c).sign
            assertEquals(0, compareStatusIds(a, a))
            assertEquals(ab, -compareStatusIds(b, a).sign)
            if (ab <= 0 && bc <= 0) assertTrue(ac <= 0)
            if (ab >= 0 && bc >= 0) assertTrue(ac >= 0)
            if (ab == 0) assertEquals(ac, bc)
            val numeric = a.toLongOrNull()
            if (numeric != null && numeric >= 0) assertEquals(0, compareStatusIds(a, "0$numeric"))
            assertEquals(canonical(a) == canonical(b), ab == 0)
        }
    }

    @Test
    fun `BUG-043 refresh union is sorted idempotent and incoming wins on aliases`() {
        forAll("BUG-043 merge", MERGE_SEED, generate = { random ->
            List(random.nextInt(ROW_LIMIT)) { random.id() to random.nextBoolean() }
        }, shrink = { Shrinkers.shrinkList(it) }) { rows ->
            val old = rows.filterNot { it.second }.map { post(it.first) } + post("01")
            val fresh = rows.filter { it.second }.map { post(it.first).copy(text = "新") } + post("1").copy(text = "新")
            val state = engine.mergeRefreshPage(old, emptyList(), fresh, CURSOR)
            val expected = (fresh + old).associateByFirstId()
            assertEquals(expected.size, state.posts.size)
            assertEquals(expected, state.posts.associateByFirstId())
            assertTrue(state.posts.zipWithNext().all { (left, right) -> compareStatusIds(left.id, right.id) > 0 })
            assertEquals(state, engine.mergeRefreshPage(state.posts, state.gaps, fresh, CURSOR))
        }
    }

    @Test
    fun `BUG-044 gap fills shrink to the lower boundary without consuming main cursor`() {
        forAll("BUG-044 gap", GAP_SEED, generate = { random ->
            random.nextInt(1, START_LIMIT) to random.nextInt(MIN_GAP, ROW_LIMIT)
        }) { (lower, width) ->
            val upper = lower + width
            val old = listOf(post(lower.toString()))
            val fresh = listOf(post(upper.toString()))
            var state = engine.mergeRefreshPage(old, emptyList(), fresh, CURSOR)
            val gap = state.gaps.single()
            assertEquals(lower.toString(), gap.lowerStatusId)
            assertEquals(upper.toString(), gap.upperStatusId)
            assertEquals(FEED, gap.feedKey)
            for (id in upper - 1 downTo lower) {
                val prior = state.gaps.single()
                val page = listOf(post(id.toString()))
                state = engine.mergeGapFillPage(state, gap.gapId, page, "gap$id")
                assertEquals(CURSOR, state.nextCursor)
                if (id > lower) {
                    val remaining = state.gaps.single()
                    assertEquals(id.toString(), remaining.upperStatusId)
                    assertTrue(id < prior.upperStatusId.toInt())
                    assertEquals(lower.toString(), remaining.lowerStatusId)
                    assertEquals("gap$id", remaining.nextCursor)
                }
            }
            assertTrue(state.gaps.isEmpty())
            assertEquals((upper downTo lower).toList(), state.posts.map { it.id.toInt() })
        }
    }

    @Test
    fun `BUG-045 anchors match posts only in their own feed and support numeric aliases`() {
        forAll("BUG-045 anchors", ANCHOR_SEED, generate = { random ->
            random.nextInt(1, START_LIMIT).toString() to FeedSortOrder.entries.random(random)
        }) { (id, order) ->
            val gap = TimelineGap(id, FEED, id, "0")
            val anchor = FeedReadAnchor(FEED, "00$id", 0, 0L)
            val entries = engine.buildDisplayList(listOf(post(id), post("0")), listOf(gap), order)
            val index = requireNotNull(engine.resolveAnchorIndex(entries, anchor))
            assertEquals(post(id), (entries[index] as TimelineEntry.Post).status)
            assertNull(engine.resolveAnchorIndex(entries, anchor.copy(feedKey = "other")))
            assertNull(engine.resolveAnchorIndex(listOf(TimelineEntry.Gap(gap)), anchor.copy(anchorStatusId = id)))
        }
    }

    @Test
    fun `BUG-060 filtering conserves counts is idempotent and shrinks under active rules`() {
        val base = listOf(MuteRule("a", MuteRuleType.KEYWORD, "甲"))
        val more = base + MuteRule("b", MuteRuleType.KEYWORD, "乙")
        forAll("BUG-060 conservation", FILTER_SEED, generate = { random ->
            List(random.nextInt(ROW_LIMIT)) { listOf("甲", "乙", "丙", "甲乙").random(random) to random.nextBoolean() }
        }, shrink = { Shrinkers.shrinkList(it) }) { rows ->
            val posts = rows.mapIndexed { index, (text, ad) -> post(index.toString(), ad).copy(text = text) }
            val first = ContentFilterEngine.filterFeed(posts, base)
            val second = ContentFilterEngine.filterFeed(posts, more)
            for ((rules, result) in listOf(base to first, more to second)) {
                val visible = result.visiblePosts
                assertEquals(posts.size, visible.size + result.adBlockedCount + result.ruleBlockedCount)
                assertEquals(rows.count { it.second }, result.adBlockedCount)
                assertEquals(visible, ContentFilterEngine.filterFeed(visible, rules).visiblePosts)
            }
            assertEquals(first.visiblePosts.filterNot { "乙" in it.text }, second.visiblePosts)
            assertEquals(posts.filter { !it.details.ads.isAd && it.text == "丙" }, second.visiblePosts)
        }
    }

    @Test
    fun `BUG-060 earliest enabled rule across reposts wins unless an ad preempts it`() {
        forAll("BUG-060 rule order", RULE_SEED, generate = { random ->
            random.nextInt(1, START_LIMIT).toString() to random.nextBoolean()
        }) { (id, reverse) ->
            val outer = MuteRule("outer$id", MuteRuleType.KEYWORD, "Outer$id")
            val inner = MuteRule("inner$id", MuteRuleType.KEYWORD, "Inner$id")
            val active = if (reverse) listOf(inner, outer) else listOf(outer, inner)
            val rules = listOf(outer.copy(id = "disabled", enabled = false)) + active
            val original = post(id).copy(text = inner.pattern.lowercase())
            val chain = post("outer").copy(text = outer.pattern, repost = post("middle").copy(repost = original))
            val match = ContentFilterEngine.evaluate(chain, rules) as FilterDecision.Filtered
            assertFalse(match.isAd)
            assertEquals(active.first().id, match.matchedRuleId)
            val promoted = chain.copy(repost = original.copy(details = post(id, ad = true).details))
            val blocked = ContentFilterEngine.evaluate(promoted, rules) as FilterDecision.Filtered
            assertTrue(blocked.isAd)
            assertNull(blocked.matchedRuleId)
        }
    }

    @Test
    fun `BUG-060 backup round trips all rule types and rejects incomplete or malformed records`() {
        forAll("BUG-060 backup", BACKUP_SEED, generate = { random ->
            List(random.nextInt(1, ROW_LIMIT)) { index ->
                MuteRule("r$index", MuteRuleType.entries.random(random), "词\"$index", random.nextBoolean())
            }
        }, shrink = { Shrinkers.shrinkList(it) }) { rules ->
            val json = MuteRuleBackup.exportJson(rules)
            assertEquals(rules, MuteRuleBackup.decodeJson(json).getOrThrow())
            assertEquals(rules, MuteRuleBackup.importJson(json).getOrThrow())
            assertTrue(MuteRuleBackup.importJson(json.dropLast(1)).isFailure)
            assertTrue(MuteRuleBackup.importJson("""[{"id":"r","type":"UNKNOWN","pattern":"x"}]""").isFailure)
            assertTrue(MuteRuleBackup.decodeJson("""[{"id":"r"}]""").isFailure)
        }
    }

    @Test
    fun `BUG-124 DLNA accepts only private IPv4 HTTP endpoints and escapes all XML metacharacters`() {
        forAll("BUG-124 DLNA", DLNA_SEED, generate = { random ->
            prefixes.random(random) to "${random.nextInt(OCTETS)}.${random.nextInt(OCTETS)}"
        }) { (network, tail) ->
            val (prefix, allowed) = network
            val host = "$prefix.$tail"
            assertEquals(allowed, "http://$host/device".toHttpUrl().isPrivateDevice)
            assertFalse("https://$host/device".toHttpUrl().isPrivateDevice)
            assertFalse("http://fixture@$host/device".toHttpUrl().isPrivateDevice)
            val device = DlnaDevice("测试", "http://10.0.$tail/control")
            val base = "https://video.weibocdn.com/$tail.mp4?x="
            val request = DlnaProtocol.buildSetAvTransportUriRequest(device, "$base&<>\"'")
            val buffer = Buffer()
            requireNotNull(request.body).writeTo(buffer)
            val xml = buffer.readUtf8()
            assertTrue("<CurrentURI>$base&amp;&lt;&gt;&quot;&apos;</CurrentURI>" in xml)
        }
    }

    @Test
    fun `BUG-129 release precedence is numeric and selects the first supported ABI regardless of asset order`() {
        forAll("BUG-129 releases", RELEASE_SEED, generate = { random ->
            Triple(random.nextInt(VERSION_LIMIT), random.nextInt(VERSION_LIMIT), abis.shuffled(random))
        }) { (minor, patch, order) ->
            val version = "1.$minor.$patch"
            val assets = (listOf("universal") + order.reversed()).joinToString { asset(it, version) }
            val json = """{"tag_name":"v$version+build","assets":[$assets]}"""
            val upgrade = requireNotNull(parseRelease(json, "0.99.99", order))
            assertEquals(version, upgrade.version)
            assertEquals("VeBo-${order.first()}.apk", upgrade.apk?.name)
            assertEquals("VeBo-universal.apk", parseRelease(json, "$version-rc.1", emptyList())?.apk?.name)
            assertNull(parseRelease(json, "$version+other", order))
            assertNull(parseRelease(json, "1.${minor + 1}.0", order))
            assertNull(parseRelease(json.replace("+build", "-rc.1"), "0.0.1", order))
            assertEquals(patch > MIN_PATCH, parseRelease(json, "1.$minor.$MIN_PATCH", order) != null)
        }
    }

    @Test
    fun `BUG-129 release URLs are scoped to HTTPS repository page and download paths`() {
        forAll("BUG-129 trusted URLs", URL_SEED, generate = { random ->
            random.nextInt(VERSION_LIMIT) to invalidOrigins.random(random)
        }) { (patch, invalid) ->
            val tag = "v1.0.$patch"
            val download = "${ProjectLinks.RELEASES_URL}/download/$tag/app.apk"
            val page = "${ProjectLinks.RELEASES_URL}/tag/$tag"
            assertTrue(isReleaseDownload(download))
            assertTrue(isReleasePage(page))
            assertFalse(isReleaseDownload(page))
            assertFalse(isReleasePage(download))
            assertFalse(isReleaseDownload(download.replace(ProjectLinks.REPO_URL, invalid)))
            assertFalse(isReleasePage(page.replace(ProjectLinks.REPO_URL, invalid)))
            assertFalse(isReleaseDownload(download.replace("app.apk", "dir%2Fapp.apk")))
            assertFalse(isReleaseDownload("$download#fragment"))
        }
    }

    @Test
    fun `BUG-130 community prompt needs seven days three distinct foreground days and persistent consent`() {
        forAll("BUG-130 prompt", PROMPT_SEED, generate = { random ->
            random.nextInt(START_LIMIT).toLong() to random.nextInt(1, ROW_LIMIT).toLong()
        }) { (start, interval) ->
            val date = LocalDate.ofEpochDay(start)
            var policy = CommunityPromptPolicy()
            repeat(ACTIVE_DAYS) { day ->
                assertFalse(policy.eligible(true, WEEK))
                val current = date.plusDays(day * interval)
                policy = policy.foreground(current)
                assertEquals(policy, policy.foreground(current).foreground(date))
            }
            assertFalse(policy.eligible(false, WEEK))
            assertFalse(policy.eligible(true, WEEK - 1))
            assertTrue(policy.eligible(true, WEEK))
            val dismissed = policy.copy(dismissed = true)
            assertEquals(dismissed, dismissed.foreground(date.plusYears(1)))
            assertFalse(dismissed.eligible(true, Long.MAX_VALUE))
        }
    }

    @Test
    fun `BUG-130 fixture redaction removes synthetic sentinels from content identities URLs and map keys`() {
        forAll("BUG-130 redaction", REDACTION_SEED, generate = { "Sentinel${it.nextInt(START_LIMIT)}Z" }) { marker ->
            val image = "https://wx1.sinaimg.cn/large/$marker.jpg"
            val raw =
                """{
                    "id":"$marker","text_raw":"$marker https://t.cn/$marker",
                    "user":{"idstr":"$marker","screen_name":"$marker","avatar_hd":"$image"},
                    "pic_infos":{"$marker":{"large":{"url":"$image"}}},
                    "url_struct":[{"short_url":"https://t.cn/$marker","long_url":"https://example.org/$marker"}],
                    "retweeted_status":{"id":"$marker","text":"$marker"},"$marker":"$marker"
                }"""
            val sanitized = FixtureSanitizer(emptySet()).sanitize(Json.parseToJsonElement(raw), "feed")
            assertFalse(marker in sanitized.toString())
            val parsed = requireNotNull(WeiboPayloads().status(sanitized))
            assertTrue(parsed.text.isNotBlank())
            assertEquals(parsed.id, parsed.author.id)
            assertEquals(parsed.id, parsed.repost?.id)
        }
    }

    private fun post(
        id: String,
        ad: Boolean = false,
    ) = template.copy(id = id, details = template.details.copy(ads = template.details.ads.copy(marked = ad)))

    private fun Random.id(): String {
        val number = nextInt(START_LIMIT)
        return listOf(number.toString(), "00$number", "x$number", boundaries.random(this)).random(this)
    }

    private fun canonical(id: String) = id.toLongOrNull()?.toString() ?: id

    private fun List<Status>.associateByFirstId() = distinctBy { canonical(it.id) }.associateBy { canonical(it.id) }

    private fun asset(
        abi: String,
        version: String,
    ): String {
        val name = "VeBo-$abi.apk"
        val url = "${ProjectLinks.RELEASES_URL}/download/v$version/$name"
        return """{"name":"$name","browser_download_url":"$url"}"""
    }

    private companion object {
        const val FEED = "fixture"
        const val CURSOR = "main"
        const val ORDER_SEED = 42001L
        const val MERGE_SEED = 43001L
        const val GAP_SEED = 44001L
        const val ANCHOR_SEED = 45001L
        const val FILTER_SEED = 60001L
        const val RULE_SEED = 60002L
        const val BACKUP_SEED = 60003L
        const val DLNA_SEED = 124001L
        const val RELEASE_SEED = 129001L
        const val URL_SEED = 129002L
        const val PROMPT_SEED = 130001L
        const val REDACTION_SEED = 130002L
        const val ROW_LIMIT = 22
        const val START_LIMIT = 10000
        const val MIN_GAP = 3
        const val OCTETS = 256
        const val VERSION_LIMIT = 120
        const val MIN_PATCH = 9
        const val WEEK = 604800000L
        const val ACTIVE_DAYS = 3
        val boundaries =
            listOf("0", "00", "9", "10", "11x", "${Long.MAX_VALUE}", "${Long.MIN_VALUE}", "9223372036854775808")
        val abis = listOf("arm64-v8a", "x86_64")
        val prefixes =
            listOf(
                "9.255" to false,
                "10.0" to true,
                "10.255" to true,
                "11.0" to false,
                "127.0" to false,
                "172.15" to false,
                "172.16" to true,
                "172.31" to true,
                "172.32" to false,
                "192.167" to false,
                "192.168" to true,
                "192.169" to false,
            )
        val invalidOrigins =
            listOf(
                "http://github.com/veritas6/VeBo",
                "https://github.com.invalid/veritas6/VeBo",
                "https://github.com/veritas6/Other",
                "https://fixture@github.com/veritas6/VeBo",
                "https://github.com:8443/veritas6/VeBo",
            )
    }
}
