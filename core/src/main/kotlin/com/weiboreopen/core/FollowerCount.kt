package com.weiboreopen.core

import org.jsoup.nodes.Element

private const val WAN_SCALE = 4
private const val YI_SCALE = 8
private const val COUNT = """(?:\d{1,3}(?:[,，]\d{3})+|\d+)(?:\.\d+)?\s*[万亿]?"""
private val standaloneCount = Regex(COUNT)
private val labeledCount = Regex("""(?:^|[\s|·]|\d|万|亿)粉丝(?:数)?\s*[:：]?\s*($COUNT)(?=$|[\s|·+]|微博|关注|人)""")
private val trailingLabel = Regex("""($COUNT)\s*粉丝""")

internal fun Element.followerCount(): Long? =
    select("p, .info, .stats, .fans, a[href*=/fans], span:contains(粉丝), div:containsOwn(粉丝), li:contains(粉丝)")
        .firstNotNullOfOrNull { field ->
            if (field.closest("a.name, a.s-nobr, .bio, .desc") != null ||
                field.selectFirst("a.name, a.s-nobr") != null
            ) {
                return@firstNotNullOfOrNull null
            }
            val text = field.text()
            val value =
                labeledCount.find(text)?.groupValues?.get(1)
                    ?: trailingLabel.matchEntire(text)?.groupValues?.get(1)
                    ?: text.takeIf { field.hasClass("fans") || field.attr("href").contains("/fans") }
            parseFollowerCount(value)
        }

internal fun parseFollowerCount(value: String?): Long? {
    val text = value?.trim()?.removeSuffix("+").orEmpty()
    if (!standaloneCount.matches(text)) return null
    val scale =
        when (text.lastOrNull()) {
            '万' -> WAN_SCALE
            '亿' -> YI_SCALE
            else -> 0
        }
    val number =
        text
            .trimEnd('万', '亿')
            .trim()
            .replace(",", "")
            .replace("，", "")
    return number
        .toBigDecimalOrNull()
        ?.movePointRight(scale)
        ?.stripTrailingZeros()
        ?.toPlainString()
        ?.toLongOrNull()
}
