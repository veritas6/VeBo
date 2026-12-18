package com.weiboreopen.core

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProfileDetailPayloadTest {
    private val payloads = WeiboPayloads()

    @Test
    fun userProfileParsesGenderRemarkAndHttpsCoverUrl() {
        val male =
            requireNotNull(
                payloads.userProfile(
                    Json.parseToJsonElement(
                        """
                        {
                          "ok": 1,
                          "data": {
                            "user": {
                              "id": 1001,
                              "screen_name": "测试博主",
                              "gender": "m",
                              "remark": "备注名",
                              "location": "广东 深圳",
                              "cover_image_phone": "http://wx1.sinaimg.cn/crop.0.0.640.640.640/cover.jpg"
                            }
                          }
                        }
                        """.trimIndent(),
                    ),
                ),
            )
        assertEquals(UserGender.Male, male.gender)
        assertEquals("备注名", male.remark)
        assertEquals("广东 深圳", male.location)
        assertEquals("https://wx1.sinaimg.cn/crop.0.0.640.640.640/cover.jpg", male.coverUrl)

        val female =
            requireNotNull(
                payloads.userProfile(
                    Json.parseToJsonElement(
                        """{"ok":1,"data":{"user":{"id":1002,"screen_name":"女博主","gender":"f"}}}""",
                    ),
                ),
            )
        assertEquals(UserGender.Female, female.gender)

        val unknown =
            requireNotNull(
                payloads.userProfile(
                    Json.parseToJsonElement(
                        """{"ok":1,"data":{"user":{"id":1003,"screen_name":"机构号","gender":"n"}}}""",
                    ),
                ),
            )
        assertEquals(UserGender.Unknown, unknown.gender)

        val unrecognized =
            requireNotNull(
                payloads.userProfile(
                    Json.parseToJsonElement(
                        """{"ok":1,"data":{"user":{"id":1004,"screen_name":"未知值","gender":"x"}}}""",
                    ),
                ),
            )
        assertEquals(UserGender.Unknown, unrecognized.gender)
    }

    @Test
    fun userProfileDetailParsesExtendedFieldsAndNormalizesPrefixes() {
        val detail =
            requireNotNull(
                payloads.userProfileDetail(
                    Json.parseToJsonElement(
                        """
                        {
                          "ok": 1,
                          "data": {
                            "uid": 1001,
                            "gender": "f",
                            "created_at": "2012-07-22 02:28:35",
                            "birthday": "11-27 射手座",
                            "ip_location": "IP属地：广东",
                            "description": "完整个人简介",
                            "verified_reason": "微博原创视频博主",
                            "education": {"school": "中国美术学院"},
                            "career": [{"company": "独立工作室"}, {"title": "摄影师"}],
                            "url": "http://example.com/portfolio"
                          }
                        }
                        """.trimIndent(),
                    ),
                    fallbackUid = "1001",
                ),
            )
        assertEquals("1001", detail.uid)
        assertEquals(UserGender.Female, detail.gender)
        assertEquals("2012-07-22", detail.createdAt)
        assertEquals("11-27 射手座", detail.birthday)
        assertEquals("广东", detail.ipLocation)
        assertEquals("完整个人简介", detail.description)
        assertEquals("微博原创视频博主", detail.verifiedReason)
        assertEquals("中国美术学院", detail.education)
        assertEquals("独立工作室 · 摄影师", detail.career)
        assertEquals("https://example.com/portfolio", detail.website)
        assertTrue(detail.hasExtendedInfo)
    }

    @Test
    fun userProfileDetailParsesRfcCreatedAtAndRejectsErrorEnvelope() {
        val detail =
            requireNotNull(
                payloads.userProfileDetail(
                    Json.parseToJsonElement(
                        """{"ok":1,"data":{"created_at":"Tue Mar 01 22:49:56 +0800 2011","ip_location":"IP属地："}}""",
                    ),
                    fallbackUid = "2002",
                ),
            )
        assertEquals("2002", detail.uid)
        assertEquals("2011-03-01", detail.createdAt)
        assertNull(detail.ipLocation)

        val failed = payloads.userProfileDetail(Json.parseToJsonElement("""{"ok":0}"""), fallbackUid = "2002")
        assertNull(failed)
    }

    @Test
    fun ajaxClientRequestsProfileDetailEndpoint() =
        runBlocking {
            MockWebServer().use { server ->
                server.enqueue(
                    MockResponse()
                        .setHeader("Content-Type", "application/json")
                        .setBody(
                            """
                            {"ok":1,"data":{"uid":6005,"created_at":"2013-06-18 09:20:00","ip_location":"IP属地：浙江"}}
                            """.trimIndent(),
                        ),
                )
                server.start()
                val api = WeiboAjaxClient(server.url("/").toString(), allowLoopback = true)
                val result = api.userProfileDetail("6005")
                val request = server.takeRequest()
                assertEquals("/ajax/profile/detail?uid=6005", request.path)
                val success = result as ApiResult.Success
                val parsed = requireNotNull(payloads.userProfileDetail(success.payload, "6005"))
                assertEquals("2013-06-18", parsed.createdAt)
                assertEquals("浙江", parsed.ipLocation)
            }
        }
}
