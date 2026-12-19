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
        val (phoneticUk, phoneticUs) = extractPhonetics(rawHtml, plainText)
        // 例句优先取窄 class（eg / example / sentence…），没有再回退 examp 等宽容器；
        // 去掉“英文例句 + 中文翻译”里的翻译，只保留英文，纯中文例句丢弃。
        val exampleSource = extractByClass(rawHtml, EXAMPLE_TEXT_CLASS)
            .ifEmpty { extractByClass(rawHtml, EXAMPLE_CLASS) }
        val examples = (exampleSource + lines.filter { EXAMPLE_LABEL.containsMatchIn(it) })
            .mapNotNull(::englishExample)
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
        val structuredDefinitions = extractDefinitionGroups(definitionSource)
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

        // “英文整句 + 中文翻译”常被行级回退当成释义：拆出英文例句，丢弃翻译。
        val mixedExamples = mutableListOf<String>()
        val finalDefinitions = definitions
            .filter { line ->
                val split = splitMixedExample(line)
                if (split == null) {
                    true
                } else {
                    mixedExamples += split.first
                    false
                }
            }
            .map(DefinitionFilter::clean)
            .filter { it.isNotEmpty() }

        return MdxEntry(
            word = word,
            phoneticUk = phoneticUk,
            phoneticUs = phoneticUs,
            definitions = finalDefinitions,
            examples = (examples + mixedExamples).distinct(),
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

    /**
     * MDict 重定向词条的目标词：正文形如 `@@@LINK=目标词`。
     *
     * 要求标记位于正文开头（允许前面只有 HTML 标签与空白），避免把正常释义中
     * 偶然出现的 `@@@LINK=` 文本误判为重定向；目标词取到行尾或标签前。
     */
    fun redirectTarget(html: String): String? = REDIRECT_TARGET.find(html)
        ?.groupValues?.get(1)?.trim()
        ?.takeIf { it.isNotEmpty() }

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
     * 英/美音标：先按“英/美/UK/US…”文字标签提取；缺一侧时再从 HTML 结构补足。
     *
     * 真实词典常把音标放在 `class="phon"` / `class="pron"` 一类元素里，且不一定带
     * “英/美”文字标签。结构线索依次为：元素 class 中的口音标记（uk/bre、us/ame）、
     * 元素前后的同类标记或文字标签；完全没有线索时按文档顺序“先英后美”配对。
     * 只补缺失的一侧，不覆盖文字标签已识别的结果。
     */
    private fun extractPhonetics(rawHtml: String, plainText: String): Pair<String?, String?> {
        var uk = findPhonetic(plainText, UK_PHONETIC)
        var us = findPhonetic(plainText, US_PHONETIC)
        if (uk != null && us != null) return uk to us

        val candidates = phoneticCandidates(rawHtml, plainText)
        candidates.forEach { candidate ->
            candidate.accents.forEach { accent ->
                when (accent) {
                    PhoneticAccent.UK -> if (uk == null) uk = candidate.value
                    PhoneticAccent.US -> if (us == null) us = candidate.value
                }
            }
        }
        // 只有一个书写音标时用整条词条的口音标记判定：英/美共享同一音标则两侧同值。
        val distinctValues = (listOfNotNull(uk, us) + candidates.map { it.value }).distinct()
        if (distinctValues.size == 1 && (uk == null || us == null)) {
            val value = distinctValues[0]
            val accents = documentAccents(rawHtml)
            if (PhoneticAccent.UK in accents && uk == null) uk = value
            if (PhoneticAccent.US in accents && us == null) us = value
        }
        val unlabeled = candidates
            .filter { it.accents.isEmpty() }
            .map { it.value }
            .filterNot { it == uk || it == us }
            .distinct()
        if (uk == null && us == null) {
            // 双音标且完全无标签：常见词典顺序为先英后美。
            if (unlabeled.size >= 2) {
                uk = unlabeled[0]
                us = unlabeled[1]
            }
        } else if (uk == null) {
            uk = unlabeled.firstOrNull()
        } else if (us == null) {
            us = unlabeled.firstOrNull()
        }
        return uk to us
    }

    /** 从 HTML 中收集音标候选：带 phon/pron/ipa class 的元素优先，其次是正文开头的斜杠音标。 */
    private fun phoneticCandidates(rawHtml: String, plainText: String): List<PhoneticCandidate> {
        val candidates = ArrayList<PhoneticCandidate>()
        PHONETIC_ELEMENT.findAll(rawHtml).forEach { match ->
            val classValue = match.groupValues[3]
            val innerText = htmlToText(match.groupValues[4])
            val elementAccents = accentFromClass(classValue) + accentFromHtml(rawHtml, match.range.first)
            val tokens = PHONETIC_TOKEN.findAll(innerText).toList()
            if (tokens.isEmpty()) {
                // 裸 IPA（如 <span class="ipa">ˈdæm.ɪ.dʒɪŋ</span>，或截断后只剩前斜杠）。
                barePhonetic(innerText)?.let { value ->
                    candidates += PhoneticCandidate(value, elementAccents)
                }
            }
            for (token in tokens) {
                val value = (token.groups[1]?.value ?: token.groups[2]?.value)?.trim()
                    ?.takeIf(::looksLikePhonetic) ?: continue
                val before = innerText.substring(0, token.range.first).takeLast(LABEL_WINDOW)
                candidates += PhoneticCandidate(
                    value = value,
                    accents = accentFromText(before)?.let(::setOf) ?: elementAccents,
                )
            }
        }
        // 没有 class 包裹的斜杠音标：只扫描正文靠前位置，并要求含 IPA 特征字符，
        // 避免把 “and/or” 之类的普通斜杠文本当成音标。
        PHONETIC_SLASH_TOKEN.findAll(plainText.take(PLAIN_TEXT_PHONETIC_LIMIT)).forEach { token ->
            val value = token.groupValues[1].trim()
            if (!looksLikePhonetic(value) || !hasIpaMark(value)) return@forEach
            val before = plainText.substring(0, token.range.first).takeLast(LABEL_WINDOW)
            candidates += PhoneticCandidate(value, accentFromText(before)?.let(::setOf) ?: emptySet())
        }
        return candidates
    }

    /**
     * 元素前文 class / 文字标签中的全部口音线索。
     *
     * 同一书写音标常同时挂在英、美两套音频下（如 `uk`、`us` 两个 region），
     * 这里返回集合，让一个音标可以同时填入英式与美式。
     */
    private fun accentFromHtml(html: String, position: Int): Set<PhoneticAccent> {
        val window = html.substring(maxOf(0, position - HTML_ACCENT_WINDOW), position)
        val accents = mutableSetOf<PhoneticAccent>()
        CLASS_ATTR.findAll(window).forEach { match ->
            accents += accentFromClass(match.groupValues[2])
        }
        accentFromText(htmlToText(window))?.let { accents += it }
        return accents
    }

    private fun accentFromClass(classValue: String): Set<PhoneticAccent> {
        val accents = mutableSetOf<PhoneticAccent>()
        if (UK_CLASS.containsMatchIn(classValue)) accents += PhoneticAccent.UK
        if (US_CLASS.containsMatchIn(classValue)) accents += PhoneticAccent.US
        return accents
    }

    /** 整条词条中出现过的口音标记（含 `uk_pron` / `us_pron` 发音链接）。 */
    private fun documentAccents(html: String): Set<PhoneticAccent> {
        val accents = mutableSetOf<PhoneticAccent>()
        CLASS_ATTR.findAll(html).forEach { match ->
            accents += accentFromClass(match.groupValues[2])
        }
        return accents
    }

    /** 取距离音标最近的口音标签（“英 … 美 /x/”中后面的音标应归美式）。 */
    private fun accentFromText(text: String): PhoneticAccent? {
        val uk = UK_LABEL.findAll(text).lastOrNull()?.range?.last
        val us = US_LABEL.findAll(text).lastOrNull()?.range?.last
        return when {
            uk == null && us == null -> null
            uk == null -> PhoneticAccent.US
            us == null -> PhoneticAccent.UK
            uk > us -> PhoneticAccent.UK
            else -> PhoneticAccent.US
        }
    }

    private fun looksLikePhonetic(value: String): Boolean {
        if (value.isEmpty() || value.length > MAX_PHONETIC_LENGTH) return false
        if (value.any(::isCjk)) return false
        return value.any { it.isLetter() }
    }

    private fun hasIpaMark(value: String): Boolean = value.any { it in IPA_MARKS }

    /** 没有斜杠/方括号包裹的裸 IPA 文本；必须含 IPA 特征字符，避免把普通单词当成音标。 */
    private fun barePhonetic(text: String): String? {
        val core = text.trim().trim('[', ']', '/', ' ').trim()
        return core.takeIf { looksLikePhonetic(it) && hasIpaMark(it) }
    }

    private fun isCjk(char: Char): Boolean =
        char in '\u3400'..'\u4DBF' || char in '\u4E00'..'\u9FFF' || char in '\uF900'..'\uFAFF'

    /** 例句只保留英文：去掉“英文 + 中文翻译”中的翻译；纯中文例句丢弃。 */
    private fun englishExample(text: String): String? {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return null
        val value = splitMixedExample(trimmed)?.first ?: trimmed
        return value.takeIf { line -> line.any { it.isLetter() && it.code < 128 } }
    }

    /**
     * “英文整句 + 中文翻译”混合行：返回（英文例句, 中文翻译）。
     *
     * 只在英文部分像一整句时拆分（长度足够、至少两个空格、以句末标点结尾），
     * 避免把含英文术语的普通中文释义误认为例句。
     */
    private fun splitMixedExample(line: String): Pair<String, String>? {
        val firstCjk = line.indexOfFirst(::isCjk)
        if (firstCjk <= 0) return null
        val english = line.substring(0, firstCjk).trim()
        val chinese = line.substring(firstCjk).trim()
        if (english.length < MIN_MIXED_EXAMPLE_LENGTH) return null
        if (english.count { it == ' ' } < 2) return null
        if (english.last() !in ".!?") return null
        if (chinese.isEmpty()) return null
        return english to chinese
    }

    /**
     * 词条的软关联目标：没有实质释义、只有“Refer to X / 参见 X / → X”一类引用时返回 X。
     *
     * 也识别正文里的 `entry://` / `bword://` 链接：释义为空，或释义就是链接文字时，
     * 视为该词条只是指向目标词条。返回 null 表示这是一条有独立内容的词条。
     */
    fun referenceTarget(word: String, definitions: List<String>, html: String): String? {
        val lines = mergeReferenceLines(
            definitions.map { it.trim() }
                .filter { it.isNotEmpty() }
                .filterNot { it.equals(word.trim(), ignoreCase = true) || POS_LINE.matches(it) },
        )
        val linkTargets = entryLinkTargets(html)
        val plainText = htmlToText(html).trim()
        // 链接式关联只在正文确实只有这个链接时成立，避免把普通词条里的同义词链接当成跳转。
        val linkOnly = linkTargets.size == 1 &&
            (plainText.isEmpty() || plainText.equals(linkTargets[0], ignoreCase = true))
        val explicit = lines.firstNotNullOfOrNull(::referenceTargetFromLine)
        val target = when {
            explicit != null && lines.all(::isReferenceLine) -> explicit
            lines.isEmpty() && linkOnly -> linkTargets[0]
            linkOnly && lines.all { it.equals(linkTargets[0], ignoreCase = true) } -> linkTargets[0]
            else -> null
        } ?: return null
        if (target.equals(word.trim(), ignoreCase = true)) return null
        return target.takeIf { it.length <= MAX_REFERENCE_LENGTH }
    }

    /**
     * 引用关键字单独成行时与下一行合并：["Refer to", "ironic"] → ["Refer to ironic"]。
     * 词典常把关键字与链接拆在两个元素里。
     */
    private fun mergeReferenceLines(lines: List<String>): List<String> {
        val merged = mutableListOf<String>()
        var index = 0
        while (index < lines.size) {
            val line = lines[index]
            if (BARE_REFERENCE_KEYWORD.matches(line) && index + 1 < lines.size) {
                merged += "$line ${lines[index + 1]}"
                index += 2
            } else {
                merged += line
                index++
            }
        }
        return merged
    }

    private fun isReferenceLine(line: String): Boolean = referenceTargetFromLine(line) != null

    private fun referenceTargetFromLine(line: String): String? {
        val trimmed = line.trim()
        val raw = REFERENCE_LINE.matchEntire(trimmed)?.groupValues?.get(1)
            ?: CHINESE_REFERENCE_LINE.matchEntire(trimmed)?.groupValues?.get(1)
            ?: SEPARATED_CHINESE_REFERENCE.matchEntire(trimmed)?.groupValues?.get(1)
            ?: return null
        val target = cleanReferenceTarget(raw) ?: return null
        // “see the light”这类普通释义：see 后面的目标以冠词/介词开头时不当作关联。
        if (WEAK_SEE_PREFIX.containsMatchIn(trimmed) &&
            REFERENCE_TARGET_STOPWORD.containsMatchIn(target)
        ) {
            return null
        }
        return target
    }

    private fun cleanReferenceTarget(raw: String): String? {
        var value = raw.trim()
            .removePrefix("→")
            .removePrefix("->")
            .trim()
        value = REFERENCE_PREFIX.replace(value, "").trim()
        value = value.trim('“', '”', '"', '\'', '「', '」', '『', '』', '《', '》')
        value = value.substringBefore('\n').substringBefore('\r').trim()
        value = value.trimEnd(
            '.', '。', ';', '；', ',', '，', ':', '：', '!', '！', '?', '？', ')', '）', ']', '】',
        )
        value = POS_SUFFIX.replace(value, "").trim()
        if (value.isEmpty() || value.length > MAX_REFERENCE_LENGTH) return null
        if (SENTENCE_END.containsMatchIn(value)) return null
        return value
    }

    /** 正文中的词条链接目标（entry:// / bword://），去掉锚点并做 URL 解码。 */
    private fun entryLinkTargets(html: String): List<String> =
        ENTRY_HREF.findAll(html)
            .mapNotNull { match ->
                val raw = match.groupValues[1].substringBefore('#').trim()
                if (raw.isEmpty()) null else decodeUrlComponent(raw).takeIf { it.isNotBlank() }
            }
            .distinct()
            .toList()

    private fun decodeUrlComponent(value: String): String = try {
        // URLDecoder 把 + 当空格；词条名里的 + 先转义保留。
        java.net.URLDecoder.decode(value.replace("+", "%2B"), Charsets.UTF_8.name())
    } catch (_: IllegalArgumentException) {
        value
    }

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

    /**
     * 按外层 sense 容器分组提取释义：组内第一条中文翻译为主释义，
     * 后续中文翻译作为次级释义并入同一行：`缓慢流动[(使)滴下，(使)慢慢流淌]`。
     *
     * 组内没有翻译元素时退回该组的行级文本。
     */
    private fun extractDefinitionGroups(html: String): List<String> =
        extractGroupsByClass(html, DEFINITION_CLASS).flatMap { groupHtml ->
            val translations = extractByClass(groupHtml, TRANSLATION_CLASS)
                .map(DefinitionFilter::clean)
                .filter { it.isNotEmpty() && DefinitionFilter.containsChinese(it) }
                .distinct()
            if (translations.isEmpty()) {
                htmlToText(groupHtml).lineSequence()
                    .map(DefinitionFilter::clean)
                    .filter { it.isNotEmpty() }
                    .toList()
            } else {
                val main = translations.first()
                val sub = translations.drop(1)
                listOf(if (sub.isEmpty()) main else "$main[${sub.joinToString("；")}]")
            }
        }

    /** 与 [extractByClass] 相同的扫描顺序，但返回每个匹配元素的内部 HTML。 */
    private fun extractGroupsByClass(html: String, classPattern: Regex): List<String> {
        val groups = mutableListOf<String>()
        var searchFrom = 0
        while (searchFrom < html.length) {
            val opening = OPENING_ELEMENT.find(html, searchFrom) ?: break
            val tag = opening.groupValues[1].lowercase()
            val classValue = CLASS_ATTR.find(opening.value)?.groupValues?.get(2)
            if (classValue == null || !classPattern.containsMatchIn(classValue)) {
                searchFrom = opening.range.last + 1
                continue
            }
            val end = findElementEnd(html, opening.range.last + 1, tag)
            if (end == null) {
                searchFrom = opening.range.last + 1
                continue
            }
            groups += html.substring(opening.range.last + 1, end)
            searchFrom = end
        }
        return groups
    }

    /**
     * 提取 class 匹配 [classPattern] 的元素文本。
     *
     * 逐个扫描开标签：class 不匹配时只前进一个标签，不用惰性正则整段吞掉内容，
     * 避免 `div.entry-body` 之类的包裹元素把嵌套的例句/释义区块排除在扫描之外。
     * 匹配元素按同名标签配对取完整内容，随后跳过整个元素。
     */
    private fun extractByClass(html: String, classPattern: Regex): List<String> {
        val result = mutableListOf<String>()
        var searchFrom = 0
        while (searchFrom < html.length) {
            val opening = OPENING_ELEMENT.find(html, searchFrom) ?: break
            val tag = opening.groupValues[1].lowercase()
            val classValue = CLASS_ATTR.find(opening.value)?.groupValues?.get(2)
            if (classValue == null || !classPattern.containsMatchIn(classValue)) {
                searchFrom = opening.range.last + 1
                continue
            }
            val end = findElementEnd(html, opening.range.last + 1, tag)
            if (end == null) {
                searchFrom = opening.range.last + 1
                continue
            }
            htmlToText(html.substring(opening.range.last + 1, end))
                .lineSequence()
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .forEach(result::add)
            searchFrom = end
        }
        return result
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

    /** 音标候选及其口音线索（空集合表示尚未判定）。 */
    private data class PhoneticCandidate(
        val value: String,
        val accents: Set<PhoneticAccent>,
    )

    private enum class PhoneticAccent { UK, US }

    private val HTML_COMMENT = Regex("<!--.*?-->", RegexOption.DOT_MATCHES_ALL)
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

    // 音标结构化提取
    private val PHONETIC_ELEMENT = Regex(
        "<(span|div|p|font|i|em|b)\\b[^>]*\\bclass\\s*=\\s*([\"'])([^\"']*(?:phon|pron|ipa|uk|us|ame|bre)[^\"']*)\\2[^>]*>(.*?)</\\1\\s*>",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
    )
    private val PHONETIC_TOKEN = Regex("\\[([^\\]]{1,60})]|/([^/\\n]{1,60})/")
    private val PHONETIC_SLASH_TOKEN = Regex("/([^/\\n]{1,60})/")
    private val UK_CLASS = Regex("(?i)(?:^|[\\s_-])(?:uk|bre|gb|rp|br)(?:$|[\\s_-])")
    private val US_CLASS = Regex("(?i)(?:^|[\\s_-])(?:us|ame|nam|ga)(?:$|[\\s_-])")
    private const val LABEL_WINDOW = 30
    private const val HTML_ACCENT_WINDOW = 500
    private const val PLAIN_TEXT_PHONETIC_LIMIT = 400
    private const val MAX_PHONETIC_LENGTH = 60
    private const val IPA_MARKS = "ˈˌːəɪʊɔæɑʌθðʃʒŋɜɒɚɝɐɵœøɨʉɘ"

    // 软关联：只有引用、没有独立释义的词条
    private val ENTRY_HREF = Regex("(?i)href\\s*=\\s*[\"']?(?:entry|bword)://([^\"'\\s>]+)")
    private val REFERENCE_LINE = Regex(
        "^(?:refer(?:s|ring)?\\s+to|see(?:\\s+also)?|cf\\.?|compare|=|→|->)\\s*[:：]?\\s*(.+)$",
        RegexOption.IGNORE_CASE,
    )
    private val CHINESE_REFERENCE_LINE = Regex("^(?:参见|参看|另见|转见|详见)\\s*[:：]?\\s*(.+)$")
    private val SEPARATED_CHINESE_REFERENCE = Regex("^(?:见|同)(?:词|条)?\\s*[:：\\s]\\s*(.+)$")
    private val WEAK_SEE_PREFIX = Regex("(?i)^see\\b")
    private val BARE_REFERENCE_KEYWORD = Regex(
        "(?i)^(?:refer(?:s|ring)?\\s+to|see(?:\\s+also)?|cf\\.?|compare|" +
            "参见|参看|另见|转见|详见|见|同|→|->|=)$",
    )
    private val REFERENCE_PREFIX = Regex(
        "(?i)^(?:the\\s+)?(?:entry|word|article)\\s+(?:for|of|on)\\s+|^词条\\s*",
    )
    private val POS_SUFFIX = Regex(
        "(?i)\\s*\\((?:n|v|vt|vi|adj|adv|prep|pron|conj|num|art|int|abbr|aux|det)\\.?\\)$",
    )
    private val REFERENCE_TARGET_STOPWORD = Regex("(?i)^(?:the|a|an|to|of|in|on|at|for|and|or)\\b")
    private val SENTENCE_END = Regex("[。；;！!？?]")
    private const val MAX_REFERENCE_LENGTH = 60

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
    /** 组内翻译元素：用于把次级解释并入主释义。 */
    private val TRANSLATION_CLASS = Regex("(?i)(?:^|[\\s_-])(trans|translation|chinese|chn|meaning)(?:$|[\\s_-])")
    private val EXAMPLE_CLASS = Regex(
        "(?i)(?:^|[\\s_-])(example|examples|examp|sentence|eg|ex)(?:$|[\\s_-])",
    )
    /** 窄例句 class：不含 examp 这种可能包裹翻译的宽容器。 */
    private val EXAMPLE_TEXT_CLASS = Regex(
        "(?i)(?:^|[\\s_-])(example|examples|sentence|eg|ex)(?:$|[\\s_-])",
    )
    private const val MIN_MIXED_EXAMPLE_LENGTH = 15
    private val POS_CLASS = Regex("(?i)(?:^|[\\s_-])(pos|part[-_]?of[-_]?speech|word[-_]?class|word[-_]?type)(?:$|[\\s_-])")
    private val EXAMPLE_LABEL = Regex("(?i)^(?:例句|examples?)\\s*[:：]")
    private val POS_LINE = Regex(
        "(?i)^(?:(?:n|v|vt|vi|adj|adv|prep|pron|conj|num|art|int|abbr|aux|det)\\.\\s*)+$",
    )
    private val SOUND_REF = Regex("""sound://([^"'<>\s]+)""")
    private val REDIRECT_TARGET = Regex(
        "^\\s*(?:<[^>]+>\\s*)*@@@LINK\\s*=\\s*([^<\\r\\n]+)",
        RegexOption.IGNORE_CASE,
    )
}
