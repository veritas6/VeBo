package com.weiboreopen.core

import okhttp3.HttpUrl
import org.jsoup.Jsoup
import org.jsoup.nodes.Document

private val authHosts =
    setOf("passport.weibo.com", "passport.weibo.cn", "security.weibo.com", "login.sina.com.cn", "login.weibo.com")
private val authPaths =
    setOf("passport", "login", "visitor", "captcha", "signin", "verify", "verification", "challenge")

internal fun HttpUrl.isAuthTarget(): Boolean =
    host in authHosts ||
        (
            (host == "weibo.com" || host.endsWith(".weibo.com") || host in setOf("127.0.0.1", "10.0.2.2")) &&
                pathSegments.any { it.lowercase().substringBefore('.') in authPaths }
        )

private val challengeHeading =
    Regex(
        """(?i)(?:微博|新浪微博|weibo)?[\s-]*(?:登录|登录微博|请先登录|请登录|安全验证|身份验证|验证码|访问验证|""" +
            """验证中心|微博登录|风控验证|(?:sina )?visitor system|login|captcha|security verification(?: required)?|""" +
            """verify your identity|security\.weibo\.com)(?:[\s-]*(?:微博|新浪微博|weibo))?[！!。]?""",
    )

private val refreshTarget = Regex("""(?i)^\s*\d+\s*;\s*url\s*=\s*['"]?([^'"\s]+)""")

private fun Document.refreshesToAuth(url: HttpUrl): Boolean =
    select("meta[http-equiv=refresh]").any {
        val target = refreshTarget.find(it.attr("content"))?.groupValues?.get(1)
        target?.let(url::resolve)?.isAuthTarget() == true
    }

internal fun Document.isSearchChallenge(url: HttpUrl): Boolean {
    val controls = "input[type=password], input[name=captcha], #captcha, .geetest_panel, iframe[src]"
    return challengeHeading.matches(title()) ||
        refreshesToAuth(url) ||
        select("h1, h2").any {
            val inContent = it.closest("nav, header, .card-user, .card-user-b, .card-wrap") != null
            !inContent && challengeHeading.matches(it.text())
        } ||
        select(controls).any { it.tagName() != "iframe" || url.resolve(it.attr("src"))?.isAuthTarget() == true } ||
        select("form[action]").any { url.resolve(it.attr("action"))?.isAuthTarget() == true } ||
        (
            selectFirst(".card-user, .card-user-b, .card-wrap, .card-no-result, nav, header") == null &&
                challengeHeading.matches(body().text())
        )
}

internal fun searchDocument(html: String): Document =
    Jsoup.parse(html).apply {
        outputSettings().prettyPrint(false)
        select("script, style, template").remove()
    }
