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

        val structuredDefinitions = extractByClass(rawHtml, DEFINITION_CLASS)
            .filterNot { it in examples || POS_LINE.matches(it) }
            .distinct()
        val definitions = DefinitionFilter.chineseOnly(
            structuredDefinitions.ifEmpty {
                lines.filter { line ->
                    !line.equals(word, ignoreCase = true) &&
                        line !in examples &&
                        !POS_LINE.matches(line) &&
                        !isPhoneticOnly(line)
                }
            }
        )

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
        "<(span|div|li|p)\\b[^>]*\\bclass\\s*=\\s*([\"'])([^\"']*)\\2[^>]*>(.*?)</\\1\\s*>",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
    )
    private val NON_CONTENT = Regex(
        "<(script|style)\\b[^>]*>.*?</\\1\\s*>",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
    )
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
