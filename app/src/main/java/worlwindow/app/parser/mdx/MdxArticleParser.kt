package worlwindow.app.parser.mdx

import worlwindow.app.parser.MdxEntry

/** 对常见 MDict HTML 结构做保守提取，无法识别的部分始终保留在 rawHtml。 */
internal object MdxArticleParser {

    fun parse(
        word: String,
        rawHtml: String,
        articleOffset: Long,
        articleLength: Int,
    ): MdxEntry {
        val plainText = htmlToText(rawHtml)
        val lines = plainText.lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .toList()
        val phoneticUk = findPhonetic(plainText, UK_PHONETIC)
        val phoneticUs = findPhonetic(plainText, US_PHONETIC)
        val examples = extractByClass(rawHtml, EXAMPLE_CLASS)
            .plus(lines.filter { EXAMPLE_LABEL.containsMatchIn(it) })
            .distinct()
        val partOfSpeech = extractByClass(rawHtml, POS_CLASS)
            .plus(lines.filter { POS_LINE.matches(it) })
            .distinct()
            .joinToString(" / ")
            .ifBlank { null }

        // 释义只取“单词释义”：先整体移除例句区块（含其中的中文翻译），再做结构化
        // 提取行级回退。OALD 等词典把例句 ul.examples 嵌在释义容器内，若不先移除，
        // 外层释义提取会把例句翻译混进卡片释义。
        val definitionSource = stripExampleSections(
            NON_CONTENT.replace(HTML_COMMENT.replace(rawHtml, ""), ""),
        )
        val definitionLines = htmlToText(definitionSource).lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .toList()
        val structuredDefinitions = extractByClass(definitionSource, DEFINITION_CLASS)
            .filterNot { it in examples || POS_LINE.matches(it) }
            .distinct()
        val fallbackDefinitions = definitionLines.filter { line ->
            !line.equals(word, ignoreCase = true) &&
                line !in examples &&
                !POS_LINE.matches(line) &&
                !isPhoneticOnly(line)
        }
        // 优先使用结构化的单词释义（例句区块已移除）；结构化结果没有中文时，
        // 回退到行级提取中的中文行（OALD 一类词典的中文在 chn/span.x 内）。
        val definitions = when {
            structuredDefinitions.any(DefinitionFilter::containsChinese) ->
                DefinitionFilter.chineseOnly(structuredDefinitions)

            fallbackDefinitions.any(DefinitionFilter::containsChinese) ->
                DefinitionFilter.chineseOnly(fallbackDefinitions)

            else -> structuredDefinitions.ifEmpty { fallbackDefinitions }
        }.filterNot { it in examples }

        return MdxEntry(
            word = word,
            phoneticUk = phoneticUk,
            phoneticUs = phoneticUs,
            definitions = definitions,
            examples = examples,
            partOfSpeech = partOfSpeech,
            rawHtml = rawHtml,
            articleOffset = articleOffset,
            articleLength = articleLength,
        )
    }

    /** 词条 HTML 中的 sound:// 音频引用（第 9 层发音优先命中，需求 十.2）；按出现顺序去重。 */
    fun soundRefs(html: String): List<String> = SOUND_REF.findAll(html)
        .map { it.groupValues[1].trim() }
        .filter { it.isNotEmpty() }
        .distinct()
        .toList()

    fun htmlToText(html: String): String {
        val withoutComments = HTML_COMMENT.replace(html, "")
        val withoutNonContent = NON_CONTENT.replace(withoutComments, "")
        val withBreaks = BLOCK_BREAK.replace(withoutNonContent, "\n")
        return decodeEntities(HTML_TAG.replace(withBreaks, ""))
            .lineSequence()
            .joinToString("\n") { line -> line.replace(WHITESPACE, " ").trim() }
            .trim()
    }

    private fun findPhonetic(text: String, pattern: Regex): String? =
        pattern.find(text)?.let { match ->
            match.groups.drop(1).firstOrNull { it?.value?.isNotBlank() == true }
                ?.value
                ?.trim()
        }

    private fun isPhoneticOnly(line: String): Boolean =
        PHONETIC_LINE.matches(line) ||
            ((UK_LABEL.containsMatchIn(line) || US_LABEL.containsMatchIn(line)) &&
                line.any { it == '[' || it == '/' })

    /**
     * 移除例句区块（class 含 example/examples/sentence/ex 的 ul/ol/dl/div/span/p/li）。
     * 按同名标签配对删除整个元素，兼容例句列表内部嵌套标签。
     */
    private fun stripExampleSections(html: String): String {
        val deletions = ArrayList<IntRange>()
        var searchFrom = 0
        while (searchFrom < html.length) {
            val opening = OPENING_ELEMENT.find(html, searchFrom) ?: break
            val tag = opening.groupValues[1].lowercase()
            val classValue = CLASS_ATTR.find(opening.value)?.groupValues?.get(2)
            if (classValue == null || !EXAMPLE_CLASS.containsMatchIn(classValue)) {
                searchFrom = opening.range.last + 1
                continue
            }
            val end = findElementEnd(html, opening.range.last + 1, tag)
            if (end == null) {
                searchFrom = opening.range.last + 1
                continue
            }
            deletions += opening.range.first until end
            searchFrom = end
        }
        if (deletions.isEmpty()) return html
        val builder = StringBuilder(html.length)
        var cursor = 0
        deletions.forEach { range ->
            if (range.first > cursor) builder.append(html, cursor, range.first)
            cursor = cursor.coerceAtLeast(range.last + 1)
        }
        if (cursor < html.length) builder.append(html, cursor, html.length)
        return builder.toString()
    }

    /** 从 [from] 开始按同名标签配对，返回元素结束位置（含闭合标签）；找不到返回 null。 */
    private fun findElementEnd(html: String, from: Int, tag: String): Int? {
        val pattern = tagPattern(tag)
        var depth = 1
        var index = from
        while (index < html.length) {
            val next = pattern.find(html, index) ?: return null
            if (next.groupValues[1].isEmpty()) depth++ else depth--
            if (depth == 0) return next.range.last + 1
            index = next.range.last + 1
        }
        return null
    }

    private fun tagPattern(tag: String): Regex =
        TAG_PATTERNS.getOrPut(tag) {
            Regex(
                "<(/?)${Regex.escape(tag)}\\b[^>]*>",
                setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
            )
        }

    private fun extractByClass(html: String, classPattern: Regex): List<String> {
        return CLASS_CONTAINER.findAll(html)
            .filter { classPattern.containsMatchIn(it.groupValues[3]) }
            .flatMap { match ->
                htmlToText(match.groupValues[4]).lineSequence()
                    .map { it.trim() }
                    .filter { it.isNotEmpty() }
            }
            .toList()
    }

    private fun decodeEntities(value: String): String {
        val named = value
            .replace("&nbsp;", " ", ignoreCase = true)
            .replace("&quot;", "\"", ignoreCase = true)
            .replace("&apos;", "'", ignoreCase = true)
            .replace("&lt;", "<", ignoreCase = true)
            .replace("&gt;", ">", ignoreCase = true)
        val numeric = NUMERIC_ENTITY.replace(named) { match ->
            val token = match.groupValues[1]
            val codePoint = if (token.startsWith("x", ignoreCase = true)) {
                token.drop(1).toIntOrNull(16)
            } else {
                token.toIntOrNull()
            }
            codePoint?.takeIf { Character.isValidCodePoint(it) }
                ?.let { String(Character.toChars(it)) }
                ?: match.value
        }
        return numeric.replace("&amp;", "&", ignoreCase = true)
    }

    private val HTML_COMMENT = Regex("<!--.*?-->", RegexOption.DOT_MATCHES_ALL)
    private val CLASS_CONTAINER = Regex(
        "<(span|div|li|p|ul|ol)\\b[^>]*\\bclass\\s*=\\s*([\"'])([^\"']*)\\2[^>]*>(.*?)</\\1\\s*>",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
    )
    private val NON_CONTENT = Regex(
        "<(script|style)\\b[^>]*>.*?</\\1\\s*>",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
    )
    private val OPENING_ELEMENT = Regex(
        "<(ul|ol|dl|div|span|p|li)\\b[^>]*>",
        RegexOption.IGNORE_CASE,
    )
    private val CLASS_ATTR = Regex(
        "\\bclass\\s*=\\s*([\"'])([^\"']*)\\1",
        RegexOption.IGNORE_CASE,
    )
    private val TAG_PATTERNS = java.util.concurrent.ConcurrentHashMap<String, Regex>()
    private val BLOCK_BREAK = Regex(
        "(?i)<(?:br\\b[^>]*|/?(?:div|p|li|tr|h[1-6]|section|article)\\b[^>]*)>"
    )
    private val HTML_TAG = Regex("<[^>]+>")
    private val WHITESPACE = Regex("[\\t\\x0B\\f ]+")
    private val NUMERIC_ENTITY = Regex("&#([xX][0-9a-fA-F]+|[0-9]+);")

    private val UK_PHONETIC = Regex(
        "(?i)(?:英(?:式|国)?|UK|BrE)\\s*[:：]?\\s*(?:\\[([^\\]]+)]|/([^/]+)/)",
    )
    private val US_PHONETIC = Regex(
        "(?i)(?:美(?:式|国)?|US|AmE|NAmE)\\s*[:：]?\\s*(?:\\[([^\\]]+)]|/([^/]+)/)",
    )
    private val UK_LABEL = Regex("(?i)(?<![A-Za-z])(?:英(?:式|国)?|UK|BrE)(?![A-Za-z])")
    private val US_LABEL = Regex("(?i)(?<![A-Za-z])(?:美(?:式|国)?|US|AmE|NAmE)(?![A-Za-z])")
    private val PHONETIC_LINE = Regex("^(?:\\[[^\\]]+]|/[^/]+/)$")
    private val DEFINITION_CLASS = Regex("(?i)(?:^|[\\s_-])(definition|def|translation|trans|meaning|chinese)(?:$|[\\s_-])")
    private val EXAMPLE_CLASS = Regex("(?i)(?:^|[\\s_-])(example|examples|sentence|ex)(?:$|[\\s_-])")
    private val POS_CLASS = Regex("(?i)(?:^|[\\s_-])(pos|part[-_]?of[-_]?speech|word[-_]?class|word[-_]?type)(?:$|[\\s_-])")
    private val EXAMPLE_LABEL = Regex("(?i)^(?:例句|examples?)\\s*[:：]")
    private val POS_LINE = Regex(
        "(?i)^(?:(?:n|v|vt|vi|adj|adv|prep|pron|conj|num|art|int|abbr|aux|det)\\.\\s*)+$",
    )
    private val SOUND_REF = Regex("""sound://([^"'<>\s]+)""")
}
