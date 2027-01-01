package worlwindow.app.ui.web

import java.util.Locale

/**
 * 词条 HTML 的媒体标记修复（参考词悦 `media_tags.dart` 的做法）。
 *
 * 不少 MDX 由转换工具生成，会把 MDict 的
 * `<a href="sound://audio/x.mp3"><img src="Audio.png"></a>`
 * 改写成 `<audio src="audio/x.mp3"><img src="Audio.png"></audio>`。
 * `<audio>` 的子内容是“浏览器支持 audio 时的回退内容”，WebView 不会渲染，
 * 喇叭图标因此消失且无法点击。这里反向改回真正的 `<a href="sound://...">`。
 */
internal fun rewriteMediaTags(html: String, darkMode: Boolean = false): String {
    if (html.isEmpty()) return html
    var result = html

    if (result.contains("<audio", ignoreCase = true)) {
        result = AUDIO_TAG.replace(result) { match ->
            val attributes = match.groupValues[1]
            val fallback = match.groupValues[2]
            val source = SRC_ATTRIBUTE.find(attributes)?.groupValues?.get(2).orEmpty()
            val lower = source.lowercase(Locale.ROOT)
            val dictionarySource = source.isNotEmpty() && (
                !source.contains("://") ||
                    lower.startsWith("sound://") ||
                    lower.startsWith("mdict://sound://")
                )
            // 外链（http/https/data…）不是词典资源，保持原样。
            if (!dictionarySource) {
                match.value
            } else {
                val href = if (lower.startsWith("sound://") || lower.startsWith("mdict://sound://")) {
                    source
                } else {
                    "sound://$source"
                }
                val content = if (IMG_TAG.containsMatchIn(fallback)) {
                    fallback
                } else {
                    fallback + speakerSpan("", darkMode)
                }
                "<a href=\"$href\">$content</a>"
            }
        }
    }

    if (result.contains("<video", ignoreCase = true)) {
        result = VIDEO_TAG.replace(result) { match ->
            val attributes = match.groupValues[1]
            if (attributes.startsWith("/") || CONTROLS_ATTRIBUTE.containsMatchIn(attributes)) {
                match.value
            } else {
                "<video$attributes controls>"
            }
        }
    }
    return injectSpeakerOnerror(result)
}

/**
 * 单遍转换发音图标：不再“检查资源是否存在”，也不再保留原 `<img>`。
 *
 * - 发音链接内的所有 `<img>` 换成统一 SVG；
 * - 空的发音链接（oaldpex 的 `<a class="sound pron-uk"></a>`）补图标，
 *   同时给 `<a>` 加 [SUPPRESS_CLASS]，抑制词典 CSS 自带的 `::before`，避免双重喇叭；
 * - 链接外但名字像发音图标的 `<img>` 也替换。
 *
 * 标签扫描是引号感知的：属性值里出现 `>` 不会把标签截断（上一版空白区域的根因）。
 */
internal fun prepareSpeakerIcons(html: String, darkMode: Boolean = false): String {
    if (html.isEmpty()) return html
    // 不碰 <script> 内容：正则改写 HTML 时最容易把脚本里的字符串改坏。
    val output = StringBuilder(html.length)
    var last = 0
    for (match in SCRIPT_BLOCK.findAll(html)) {
        output.append(transformSpeakerIcons(html.substring(last, match.range.first), darkMode))
        output.append(match.value)
        last = match.range.last + 1
    }
    output.append(transformSpeakerIcons(html.substring(last), darkMode))
    return output.toString()
}

private fun transformSpeakerIcons(html: String, darkMode: Boolean): String {
    if (html.isEmpty()) return html

    val insideLinks = replaceAnchors(html) { block ->
        val opening = ANCHOR_OPENING.find(block)?.value ?: return@replaceAnchors block
        if (!SOUND_TARGET.containsMatchIn(opening)) return@replaceAnchors block

        var icons = 0
        var replaced = IMG_ELEMENT.replace(block) { image ->
            icons++
            speakerSpan("$opening ${SRC_VALUE.find(image.value)?.groupValues?.get(2).orEmpty()}", darkMode)
        }
        if (icons == 0) {
            val inner = block.substring(opening.length).substringBeforeLast("</a>", "")
            if (inner.isBlank()) {
                icons++
                replaced = opening + speakerSpan(opening, darkMode) + block.substring(opening.length)
            }
        }
        if (icons > 0) {
            replaced = replaced.replaceFirst(opening, withClass(opening, SUPPRESS_CLASS))
        }
        replaced
    }

    return IMG_ELEMENT.replace(insideLinks) { image ->
        val source = SRC_VALUE.find(image.value)?.groupValues?.get(2).orEmpty()
        if (source.isEmpty() || !SPEAKER_NAME.containsMatchIn(source)) {
            image.value
        } else {
            speakerSpan(source, darkMode)
        }
    }
}

/**
 * 线性替换 `<a ...>…</a>` 区块。
 *
 * 不用惰性正则 `.*?`：真实词典里大量未闭合的 `<a>` 会让每个起点都扫到文末
 * （26 万字实测 3 秒）。这里每个字符最多扫描一次；找不到闭合标签时保留剩余原文。
 */
private fun replaceAnchors(html: String, transform: (String) -> String): String {
    if (!html.contains("<a", ignoreCase = true)) return html
    val builder = StringBuilder(html.length)
    var copied = 0
    var from = 0
    while (from < html.length) {
        val opening = ANCHOR_OPENING.find(html, from) ?: break
        val closeStart = html.indexOf("</a", opening.range.last + 1, ignoreCase = true)
        if (closeStart < 0) break
        val closeEnd = html.indexOf('>', closeStart)
            .let { if (it < 0) html.length else it + 1 }
        if (opening.range.first > copied) {
            builder.append(html, copied, opening.range.first)
        }
        builder.append(transform(html.substring(opening.range.first, closeEnd)))
        copied = closeEnd
        from = closeEnd
    }
    if (copied == 0) return html
    if (copied < html.length) builder.append(html, copied, html.length)
    return builder.toString()
}

/**
 * 给发音类 `<img>` 增加内联 `onerror`，只写一个短函数调用。
 *
 * 绝不在属性里放 SVG/引号：属性值保持简单，后续任何标签扫描都不会被截断。
 * 真正的替换逻辑在 [ArticleWebView] 注入的脚本里（`window.__wwSpeakerError`）。
 */
internal fun injectSpeakerOnerror(html: String): String {
    if (!html.contains("<img", ignoreCase = true)) return html
    return IMG_ELEMENT.replace(html) { match ->
        val tag = match.value
        if (tag.contains("onerror", ignoreCase = true)) return@replace tag
        val source = SRC_VALUE.find(tag)?.groupValues?.get(2).orEmpty()
        if (!SPEAKER_NAME.containsMatchIn(source)) return@replace tag
        val head = if (tag.endsWith("/>")) tag.dropLast(2) else tag.dropLast(1)
        "$head onerror=\"window.__wwSpeakerError&&window.__wwSpeakerError(this)\">"
    }
}

/**
 * 内联喇叭图标：实心喇叭 + 声波。
 *
 * 路径来自 oaldpex 内嵌 `oalecd9` 字体的 `🔊` 字形（viewBox 929×794），
 * 形状与参考词典一致；颜色由 [speakerSpan] 决定。
 */
internal const val SPEAKER_ICON_SVG =
    "<svg xmlns=\"http://www.w3.org/2000/svg\" viewBox=\"0 0 929 794\" " +
        "width=\"1.17em\" height=\"1em\" aria-hidden=\"true\">" +
        "<path fill=\"currentColor\" d=\"M429 700Q429 715 418 725.5Q407 736 393 736Q378 736 368 726" +
        "L182 540L36 540Q21 540 10.5 529.5Q0 519 0 504L0 290Q0 275 10.5 264.5Q21 254 36 254L182 254" +
        "L368 68Q377 58 393 58Q407 58 418 68.5Q429 79 429 93L429 700ZM643 397Q643 439 619.5 475.5" +
        "Q596 512 556 528Q550 531 542 531Q528 531 517.5 520.5Q507 510 507 495Q507 479 517 471.5" +
        "Q527 464 539 455.5Q551 447 561 434.5Q571 422 571 397Q571 372 561 359Q551 346 539 338" +
        "Q527 330 517 322.5Q507 315 507 299Q507 284 517.5 273.5Q528 263 542 263Q552 263 556 266" +
        "Q596 281 619.5 318Q643 355 643 397ZM786 397Q786 439 773.5 479.5Q761 520 738.5 554.5" +
        "Q716 589 684 616.5Q652 644 613 660Q603 662 599 662Q584 662 573 651.5Q562 641 562 627" +
        "Q562 615 568 607Q574 599 584 594Q595 588 605.5 582.5Q616 577 627 569Q669 539 691.5 493.5" +
        "Q714 448 714 397Q714 346 691.5 300.5Q669 255 627 224Q616 216 605.5 211Q595 206 584 200" +
        "Q574 195 568 187Q562 179 562 167Q562 152 573 141.5Q584 131 598 131Q605 131 613 134" +
        "Q652 151 684 178Q716 205 738.5 239.5Q761 274 773.5 314.5Q786 355 786 397ZM929 397" +
        "Q929 461 910.5 521Q892 581 858 632.5Q824 684 776 725Q728 766 669 791Q663 794 655 794" +
        "Q640 794 629.5 783Q619 772 619 758Q619 746 624.5 738.5Q630 731 641 725Q646 722 652.5 719.5" +
        "Q659 717 666 713Q689 701 711 685Q780 634 818.5 558.5Q857 483 857 397Q857 311 818.5 235.5" +
        "Q780 160 711 109Q700 101 688.5 94Q677 87 666 80Q659 77 652.5 74.5Q646 72 641 69" +
        "Q630 63 624.5 55.5Q619 48 619 36Q619 21 629.5 10.5Q640 0 655 0Q663 0 669 3Q728 28 776 68.5" +
        "Q824 109 858 161Q892 213 910.5 273Q929 333 929 397Z\"/></svg>"

/**
 * 统一喇叭占位：浅色沿用 oaldpex 的蓝/红，深色直接输出反色后的橙/青绿。
 *
 * 深色目标色直接生成而不依赖整页反色脚本，这样自带暗色模式的词典（不走反色）
 * 也能得到一致的喇叭配色；反色脚本会跳过 .ww-speaker-fallback，避免二次反色。
 */
internal fun speakerSpan(context: String, darkMode: Boolean = false): String {
    val color = speakerColor(context, darkMode)
    return "<span class=\"ww-speaker-fallback\" style=\"color:$color;opacity:.7\">" +
        SPEAKER_ICON_SVG + "</span>"
}

private fun speakerColor(context: String, darkMode: Boolean): String {
    val us = US_HINTS.containsMatchIn(context.lowercase(Locale.ROOT))
    return when {
        darkMode && us -> US_DARK_COLOR
        darkMode -> UK_DARK_COLOR
        us -> US_COLOR
        else -> UK_COLOR
    }
}

/** 插入我们自己的图标后，用它抑制词典 CSS 自带的伪元素图标。 */
internal const val SUPPRESS_CLASS = "ww-speaker-filled"

private fun withClass(opening: String, className: String): String {
    val classAttribute = Regex("""\bclass\s*=\s*(["'])(.*?)\1""", RegexOption.IGNORE_CASE)
    val match = classAttribute.find(opening)
    return if (match != null) {
        val quote = match.groupValues[1]
        val classes = match.groupValues[2]
        opening.replaceRange(match.range, "class=$quote$classes $className$quote")
    } else {
        opening.replaceFirst(Regex("""^<a\b""", RegexOption.IGNORE_CASE), "<a class=\"$className\"")
    }
}

internal const val UK_COLOR = "#0072cf"
internal const val US_COLOR = "#de002d"

/** 深色模式喇叭色：上述两色经逐通道反色（255 - c）后的结果。 */
internal const val UK_DARK_COLOR = "#ff8d30"
internal const val US_DARK_COLOR = "#21ffd2"

private val US_HINTS = Regex("""(pron-us|us_pron|_us_|/us/|\bame\b|american)""")

// 回退内容有界：未闭合的 <audio> 不应让惰性匹配一路扫到文末。
private val AUDIO_TAG = Regex(
    """<\s*audio\b([^>]*)>(.{0,20000}?)<\s*/\s*audio\s*>""",
    setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
)

private val VIDEO_TAG = Regex("""<\s*video\b([^>]*)>""", RegexOption.IGNORE_CASE)

private val SRC_ATTRIBUTE = Regex("""\bsrc\s*=\s*(["'])([^"']+)\1""", RegexOption.IGNORE_CASE)

private val IMG_TAG = Regex("""<\s*img\b""", RegexOption.IGNORE_CASE)

private val CONTROLS_ATTRIBUTE = Regex("""(?:^|\s)controls(?:\s|=|/|$)""", RegexOption.IGNORE_CASE)

/** 引号感知的 `<img>`：属性值里的 `>` 不会被当成标签结束。 */
private val IMG_ELEMENT = Regex("""<img\b(?:[^>"']|"[^"]*"|'[^']*')*>""", RegexOption.IGNORE_CASE)

private val SRC_VALUE = Regex("""\bsrc\s*=\s*(["'])([^"']+)\1""", RegexOption.IGNORE_CASE)

private val SPEAKER_NAME = Regex("""(spkr|speaker|pron|audio)""", RegexOption.IGNORE_CASE)

private val ANCHOR_OPENING = Regex(
    """<a\b(?:[^>"']|"[^"]*"|'[^']*')*>""",
    RegexOption.IGNORE_CASE,
)

/** 开标签里出现发音目标：sound://、音频扩展名或 play(...)。 */
private val SOUND_TARGET = Regex(
    """(?:href|onclick)\s*=\s*["'][^"']*(?:sound:|\.mp3|\.wav|\.ogg|\.m4a|play\s*\()""",
    RegexOption.IGNORE_CASE,
)

/** `<script>` 块：发音图标改写必须跳过，避免改坏脚本里的字符串。 */
private val SCRIPT_BLOCK = Regex(
    """<script\b[^>]*>.*?</script>""",
    setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
)
