package com.weiboreopen.core

import com.weiboreopen.testing.forAll
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.HttpURLConnection.HTTP_OK
import java.time.Instant
import java.util.concurrent.TimeUnit
import kotlin.random.Random

class ProtocolsAndReceiptsPropertyTest {
    private val payloads = WeiboPayloads()
    private val social = SocialPayloads(null)

    @Test
    fun `BUG-015 BUG-016 BUG-017 rejection wins only inside the receipt chain`() {
        forAll("BUG-015/016/017 receipt scope", RECEIPT_SEED, generate = { random ->
            val error = listOf("ok", "success", "result", "errno", "error_code", "error").random(random)
            val value = if (error in flags) "false" else random.id()
            val node = listOf("mblog", "status", "comment", "result").random(random)
            Triple(random.id(), node, """{"$error":$value}""")
        }) { (id, node, rejection) ->
            val data = """{"id":"$id","$node":{"result":{"result":$rejection}}}"""
            assertFalse(receipt("""{"ok":1,"data":$data}""").success)
            assertFalse(receipt("""{"ok":1,"id":"$id","$node":$rejection}""").success)
            val unrelated = """{"id":"$id","$node":{"user":$rejection}}"""
            assertEquals(id, receipt(unrelated).id)
            assertFalse(receipt("""{"user":{"ok":1,"id":"$id"}}""").success)
        }
    }

    @Test
    fun `BUG-017 BUG-018 creation needs acknowledgement or numeric ID and upload needs picture ID`() {
        forAll("BUG-017/018 identifiers", ID_SEED, generate = { random ->
            val bad = listOf("", "0", "000", "x${random.id()}", "-1", " ").random(random)
            Triple(random.id(), bad, listOf("id", "idstr", "mid").random(random))
        }) { (id, bad, key) ->
            assertFalse(receipt("""{"data":{"$key":"$bad"}}""").success)
            assertTrue(receipt("""{"ok":1,"$key":"$bad"}""").success)
            assertEquals(id, receipt("""{"$key":"$id"}""").id)
            listOf("null", "true", "0", "\" \"", "{}", "[]").forEach { pid ->
                assertFalse(receipt("""{"ok":1,"data":{"pics":[{"pid":$pid}]}}""", upload = true).success)
            }
            val pic = """{"pid":"img$id"}"""
            assertEquals("img$id", receipt("""{"data":{"pics":[$pic]}}""", upload = true).id)
            assertFalse(receipt("""{"ok":1,"pics":[$pic,{"errno":$id}]}""", upload = true).success)
        }
    }

    @Test
    fun `BUG-067 mixed delete receipts cannot confirm a different message or a conversation`() {
        forAll("BUG-067 delete", DELETE_SEED, generate = { it.id() to idKeys.random(it) }) { (id, key) ->
            val valid = Json.parseToJsonElement("""{"$key":"$id"}""")
            assertTrue(social.deletedMessage(valid, id).success)
            assertFalse(social.deletedMessageThread(valid).success)
            val conflict = Json.parseToJsonElement("""{"ok":1,"id":"$id","data":{"$key":"${id}1"}}""")
            assertFalse(social.deletedMessage(conflict, id).success)
            val rejected = Json.parseToJsonElement("""{"ok":1,"data":{"id":$id,"success":false}}""")
            assertFalse(social.deletedMessageThread(rejected).success)
            assertTrue(social.deletedMessageThread(Json.parseToJsonElement("""{"data":{"result":true}}""")).success)
        }
    }

    @Test
    fun `BUG-035 BUG-036 damaged draft visibility stays blocked across serialization`() {
        forAll("BUG-035/036 draft options", DRAFT_SEED, generate = { random ->
            val id = random.id()
            DraftPost(
                id,
                DraftMode.Publish,
                text = "测试$id",
                imageUris = listOf("content://fixture/$id"),
                alsoRepost = random.nextBoolean(),
                alsoComment = random.nextBoolean(),
                visibility = PostVisibility.entries.random(random),
                declaration = ContentDeclaration.entries.random(random),
                contentWarning = random.nextBoolean(),
            )
        }) { draft ->
            val entity = draft.toEntity()
            assertEquals(draft, entity.toDraft())
            val unknown = """{"visibility":"future${draft.id}"}"""
            for (options in listOf(unknown, "{", """{"visibility":6}""", """{"visibility":null}""")) {
                val recovered = requireNotNull(entity.copy(optionsJson = options).toDraft())
                assertNull(recovered.visibility)
                assertNull(requireNotNull(recovered.toEntity().toDraft()).visibility)
            }
        }
    }

    @Test
    fun `BUG-038 publish maps visibility to the web protocol`() =
        httpCases("BUG-038 publish", { it.id() to PostVisibility.entries.random(it) }) { (id, visibility) ->
            val expected =
                when (visibility) {
                    PostVisibility.Public -> null
                    PostVisibility.Followers -> "10"
                    PostVisibility.CloseFriends -> "6"
                    PostVisibility.OnlyMe -> "1"
                }
            assertTrue(api.publishStatus(id, listOf("p$id"), visibility) is ApiResult.Success)
            val body = post("statuses/update")
            assertEquals(expected?.let { JsonPrimitive(it) }, body["visible"])
            assertEquals(JsonPrimitive("p$id"), body["pic_id"])
        }

    @Test
    fun `BUG-079 BUG-083 follow and block use directional paths and typed fields`() =
        httpCases("BUG-079/083 graph", { Triple(it.id(), it.nextBoolean(), it.nextBoolean()) }) { (id, add, block) ->
            if (block) {
                assertTrue(api.setBlockUser(id, add).success)
                val expected =
                    buildJsonObject {
                        put("uid", id)
                        if (add) {
                            put("status", 1)
                            put("interact", 1)
                            put("follow", 1)
                        }
                    }
                assertEquals(expected, post(if (add) "statuses/filterUser" else "statuses/deleteFilters"))
            } else {
                assertTrue(payloads.writeResult(api.setFollow(id, add)).success)
                val key = if (add) "friend_uid" else "uid"
                val path = if (add) "friendships/create" else "friendships/destory"
                assertEquals(buildJsonObject { put(key, id) }, post(path))
            }
        }

    @Test
    fun `BUG-080 special follow requires both ok and result`() =
        httpCases("BUG-080 special", { random ->
            Triple(random.id(), random.nextBoolean(), specialReceipts.random(random))
        }) { (id, add, receipt) ->
            response = receipt.first
            assertEquals(receipt.second, api.setSpecialFollow(id, add).success)
            val path = if (add) "friendships/specialAdd" else "friendships/specialDestory"
            assertEquals(buildJsonObject { put("touid", id) }, post(path))
        }

    @Test
    fun `BUG-081 CRUD uses profile group paths and list IDs`() =
        httpCases("BUG-081 CRUD", { it.id() to listOf("create", "update", "destroy").random(it) }) { (id, operation) ->
            val name = "组$id"
            response = """{"ok":1,"data":{"idstr":"$id","name":"$name"}}"""
            when (operation) {
                "create" -> assertEquals(id, (api.createFriendGroup(name) as WeiboResult.Success).value.id)
                "update" -> assertTrue(api.renameFriendGroup(id, name).success)
                else -> assertTrue(api.deleteFriendGroup(id).success)
            }
            val expected =
                buildJsonObject {
                    if (operation != "create") put("list_id", id)
                    if (operation != "destroy") put("name", name)
                }
            assertEquals(expected, post("profile/${operation}Group"))
        }

    @Test
    fun `BUG-082 setGroup replaces the exact deduplicated set`() =
        httpCases("BUG-082 replacement", { random ->
            Triple(random.id(), List(random.nextInt(GROUP_LIMIT)) { random.id() }, random.nextBoolean())
        }) { (uid, ids, add) ->
            val target = if (add) uid else ids.firstOrNull() ?: uid
            val rows = (ids + ids.take(1)).joinToString { """{"gid":"$it"}""" }
            response = """{"ok":1,"data":[$rows]}"""
            assertTrue(api.updateGroupMember(target, uid, add).success)
            assertEquals("/ajax/profile/getGroupList?uid=$uid", get().path)
            val original = ids.toSet()
            val updated = if (add) original + target else original - target
            val expected =
                buildJsonObject {
                    put("uids", uid)
                    if (original.isNotEmpty()) put("origin_list_ids", original.joinToString(","))
                    if (updated.isNotEmpty()) put("list_ids", updated.joinToString(","))
                }
            assertEquals(expected, post("profile/setGroup"))
        }

    @Test
    fun `BUG-082 INV-01 partial or rejected membership never reaches setGroup`() =
        httpCases("BUG-082/INV-01 fail closed", { random ->
            Triple(random.id(), invalidMembership.random(random), random.nextBoolean())
        }) { (id, data, add) ->
            response = """{"ok":1,"data":$data}"""
            val before = server.requestCount
            val result = api.updateGroupMember("${id}1", id, add)
            assertEquals(before + 1, server.requestCount)
            assertEquals("/ajax/profile/getGroupList?uid=$id", get().path)
            assertFalse(result.success)
        }

    @Test
    fun `BUG-084 history sends mid and a positive page and keeps absent versions`() =
        httpCases("BUG-084 history", { it.id() to it.nextInt() }) { (id, page) ->
            val time = "2026-01-01T00:00:00Z"
            val row = """{"history_type":2,"modify_visible_at":"$time","created_at":"2025-01-01T00:00:00Z"}"""
            response = """{"ok":1,"data":[$row]}"""
            val revision = (api.statusEditHistory(id, page) as WeiboResult.Success).value.revisions.single()
            val url = requireNotNull(get().requestUrl)
            assertEquals("/ajax/statuses/editHistory", url.encodedPath)
            assertEquals(id, url.queryParameter("mid"))
            assertNull(url.queryParameter("id"))
            assertEquals(page.coerceAtLeast(1).toString(), url.queryParameter("page"))
            assertNull(revision.version)
            assertTrue(revision.isVisibilityChange)
            assertEquals(Instant.parse(time), revision.editedAt)
            assertNull(social.revisions(Json.parseToJsonElement("""{"ok":1,"data":{"id":"$id"}}""")))
        }

    @Test
    fun `BUG-055 BUG-056 nested groups prefer gid and route with the correct filter`() =
        httpCases("BUG-055/056 routes", { random ->
            routes.random(random) to random.id()
        }) { (route, suffix) ->
            val (prefix, path) = route
            val id = prefix + suffix
            val type = if (path == "hottimeline") "8888" else "20"
            val row = """{"gid":"$id","title":"new","type":"$type","containerid":"c$id"}"""
            val legacy = """{"list_id":"$id","name":"old"}"""
            val json = """{"data":{"groups":[$legacy,{"group":[$row,$row]}]}}"""
            val group = payloads.groups(Json.parseToJsonElement(json)).single()
            assertEquals("new", group.name)
            assertTrue(api.groupTimeline(group) is ApiResult.Success)
            val url = requireNotNull(get().requestUrl)
            assertEquals("/ajax/feed/$path", url.encodedPath)
            assertEquals(id.takeIf { prefix.startsWith("11") }, url.queryParameter("fid"))
            assertEquals(id, url.queryParameter(if (path == "hottimeline") "group_id" else "list_id"))
        }

    private fun receipt(
        body: String,
        upload: Boolean = false,
    ) = payloads.writeResult(ApiResult.Success(HTTP_OK, 0L, Json.parseToJsonElement(body)), upload)

    private fun Random.id() = nextInt(MIN_ID, MAX_ID).toString()

    private fun <T> httpCases(
        name: String,
        generate: (Random) -> T,
        check: suspend Loopback.(T) -> Unit,
    ) {
        MockWebServer().use { server ->
            val loopback = Loopback(server)
            forAll(name, name.hashCode().toLong(), HTTP_TRIALS, generate) { sample ->
                runBlocking { loopback.check(sample) }
            }
        }
    }

    private class Loopback(
        val server: MockWebServer,
    ) : Dispatcher() {
        @Volatile var response = """{"ok":1}"""
        val api = WeiboAjaxClient(server.url("/").toString().trimEnd('/'), allowLoopback = true)

        init {
            server.dispatcher = this
        }

        override fun dispatch(request: RecordedRequest): MockResponse {
            val body = if (request.path == "/ajax/profile/setGroup") """{"ok":1,"result":true}""" else response
            return MockResponse().setHeader("Connection", "close").setBody(body)
        }

        fun get(): RecordedRequest = request().also { assertEquals("GET", it.method) }

        fun post(path: String): JsonObject {
            val request = request()
            assertEquals("POST", request.method)
            assertEquals("/ajax/$path", request.path)
            return Json.parseToJsonElement(request.body.readUtf8()).jsonObject
        }

        private fun request() = requireNotNull(server.takeRequest(1, TimeUnit.SECONDS))
    }

    private companion object {
        const val RECEIPT_SEED = 15016L
        const val ID_SEED = 17018L
        const val DELETE_SEED = 67001L
        const val DRAFT_SEED = 35036L
        const val MIN_ID = 10000
        const val MAX_ID = 99999
        const val GROUP_LIMIT = 8
        const val HTTP_TRIALS = 50
        val idKeys = listOf("id", "mid", "idstr")
        val flags = setOf("ok", "success", "result")
        val invalidMembership =
            listOf(
                """[{"idstr":"7"},{}]""",
                """[null,{"gid":"7"}]""",
                """{"lists":[{"id":"7"},{"gid":"bad"}]}""",
                """{"groups":[{"id":"7"},{"list_id":"0"}]}""",
                """{"ok":0,"groups":[{"gid":"7"}]}""",
            )
        val specialReceipts =
            listOf(
                """{"ok":1,"result":true}""" to true,
                """{"ok":1,"result":1}""" to true,
                """{"ok":1}""" to false,
                """{"ok":0,"result":true}""" to false,
                """{"ok":1,"result":false}""" to false,
                """{"result":true}""" to false,
                """{"id":"731","result":true}""" to false,
            )
        val routes =
            listOf(
                "10280" to "hottimeline",
                "10001" to "friendstimeline",
                "11000" to "friendstimeline",
                "11001" to "friendstimeline",
                "11002" to "friendstimeline",
                "77000" to "groupstimeline",
            )
    }
}
