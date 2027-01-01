package worlwindow.app.parser.mdx

import worlwindow.app.parser.MdxEntry
import java.util.Locale

/** 对常见 MDict HTML 结构做保守提取，无法识别的部分始终保留在 rawHtml。 */
internal object MdxArticleParser {

    fun parse(
        word: String,
        rawHtml: String,
        articleOffset: Long,
        articleLength: Int,
    ): MdxEntry = parseInternal(word, rawHtml, articleOffset, articleLength)

    /**
     * 解析正文并同时提取例句音频：例句单元只扫描一次。
     *
     * 分开调用 [parse] 与 [exampleAudio] 会对同一词条重复做一遍例句扫描
     * （节点扫描 + 单元文本清洗），大词条上这部分开销不小。
     */
    fun parseWithAudio(
        word: String,
        rawHtml: String,
        articleOffset: Long,
        articleLength: Int,
    ): Pair<MdxEntry, Map<String, List<String>>> {
        // 元素扫描只做一次：例句、音标、词性共用同一份节点表。
        val nodes = elementNodes(rawHtml)
        val ranges = exampleRanges(rawHtml, nodes)
        return parseInternal(word, rawHtml, articleOffset, articleLength, nodes, ranges) to
            exampleAudio(rawHtml, word, ranges)
    }

    /**
     * 入库用的一次性解析：复用同一份节点/例句范围，避免搜索冷解析时重复扫 HTML。
     */
    fun parseForStorage(
        word: String,
        rawHtml: String,
        articleOffset: Long,
        articleLength: Int,
    ): ParsedContent {
        val nodes = elementNodes(rawHtml)
        val ranges = exampleRanges(rawHtml, nodes)
        val parsed = parseInternal(word, rawHtml, articleOffset, articleLength, nodes, ranges)
        return ParsedContent(
            entry = parsed,
            exampleAudio = exampleAudio(rawHtml, word, ranges),
            soundRefs = soundRefs(rawHtml),
            soundRefsByWord = soundRefsByWord(rawHtml),
            phoneticsByWord = phoneticsByWord(rawHtml, nodes),
        )
    }

    data class ParsedContent(
        val entry: MdxEntry,
        val exampleAudio: Map<String, List<String>>,
        val soundRefs: List<String>,
        val soundRefsByWord: Map<String, List<String>>,
        val phoneticsByWord: Map<String, WordPhonetic>,
    )

    private fun parseInternal(
        word: String,
        rawHtml: String,
        articleOffset: Long,
        articleLength: Int,
        nodes: List<ElementNode> = elementNodes(rawHtml),
        ranges: List<ExampleRange> = exampleRanges(rawHtml, nodes),
    ): MdxEntry {
        val plainText = htmlToText(rawHtml)
        val lines = plainText.lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .toList()
        val (phoneticUk, phoneticUs) = extractPhonetics(rawHtml, plainText, nodes)
        // 例句按最窄单元提取（li / span.example / .x）：同一单元里的英文与音频互相对应；
        // 先按结构移除中文翻译元素，再对残留中文截断，只保留英文。
        val examples = (examplesFrom(rawHtml, ranges) +
            lines.filter { EXAMPLE_LABEL.containsMatchIn(it) }.mapNotNull(::englishExample))
            .distinct()
        val partOfSpeech = extractByClass(rawHtml, POS_CLASS, nodes)
            .plus(lines.filter { POS_LINE.matches(it) })
            .distinct()
            .joinToString(" / ")
            .ifBlank { null }

        // 释义只取“单词释义”：先整体移除例句区块（含其中的中文翻译），再做结构化
        // 提取行级回退。OALD 等词典把例句 ul.examples 嵌在释义容器内，若不先移除，
        // 外层释义提取会把例句翻译混进卡片释义。
        val definitionSource = stripExampleSections(
            removeNonContent(removeComments(rawHtml)),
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
     * 例句文本 → 该例句单元内的 sound:// 音频引用。
     *
     * 以最窄单元（.x / .unx、li、span.example…）为单位：音频只归属同一单元，
     * 不再把整个 ul 的音频分给组内每一条例句。文本提取与 [parse] 使用同一套
     * 清洗规则，保证键完全一致。
     *
     * [headword] 用于排除派生词（runon）的例句：deference 词条里 deferential
     * 的例句不应算到 deference 名下。空字符串表示不做归属过滤。
     */
    fun exampleAudio(html: String, headword: String = ""): Map<String, List<String>> =
        exampleAudio(html, headword, exampleRanges(html))

    /** 例句音频提取：复用调用方已经算好的例句单元（见 [parseWithAudio]）。 */
    private fun exampleAudio(
        html: String,
        headword: String,
        ranges: List<ExampleRange>,
    ): Map<String, List<String>> {
        val result = LinkedHashMap<String, MutableList<String>>()
        val normalizedHeadword = normalizeToken(headword)
        ranges.forEach { range ->
            val content = html.substring(range.contentStart, range.contentEnd)
            // data-href 里的 `_go#_gbs_1.mp3` 只是在线地址备份，离线资源以 href 为准。
            val refs = soundRefs(content).filterNot { it.contains('#') }
            if (refs.isEmpty()) return@forEach
            val owner = exampleOwnerBefore(html, range.position)
            if (normalizedHeadword.isNotEmpty() && owner != null &&
                normalizeToken(owner) != normalizedHeadword
            ) {
                return@forEach
            }
            val texts = unitTexts(html, range)
            when {
                texts.size == 1 ->
                    result.getOrPut(texts[0]) { mutableListOf() }.addAll(refs)

                texts.size == refs.size -> texts.forEachIndexed { index, text ->
                    result.getOrPut(text) { mutableListOf() }.add(refs[index])
                }
                // 数量对不上时宁可不收：整组共用会把别的例句音频张冠李戴。
            }
        }
        return result.mapValues { (_, refs) -> refs.distinct() }
    }

    /**
     * 按单词归属的 sound:// 音频引用：取音频链接 title 的前缀作为归属词
     * （Cambridge 等词典写作 `title="abdication: listen to ..."`）。
     *
     * 同一词条里主词与派生词（runon）的音频混在一起，平铺列表无法区分；
     * 跳转别名据此找到自己的音频。没有 title 的链接不归属任何单词。
     */
    fun soundRefsByWord(html: String): Map<String, List<String>> {
        val result = LinkedHashMap<String, MutableList<String>>()
        for (anchor in SOUND_ANCHOR.findAll(html)) {
            val tag = anchor.value
            val ref = SOUND_REF.find(tag)?.groupValues?.get(1)?.trim().orEmpty()
            if (ref.isEmpty()) continue
            val owner = TITLE_ATTR.find(tag)?.groupValues?.get(1)
                ?.substringBefore(':')
                ?.trim()
                ?.lowercase(Locale.ROOT)
                .orEmpty()
            if (owner.isEmpty()) continue
            result.getOrPut(owner) { mutableListOf() } += ref
        }
        return result.mapValues { (_, refs) -> refs.distinct() }
    }

    /**
     * 某个单词优先的 sound:// 引用：该单词自己的音频排在最前，其余音频保留兜底。
     *
     * 同一词条里主词与派生词（runon）的音频混在一起时，直接取全量列表会先播到
     * 主词的音频（如查 fornication 却播了 fornicate）。
     */
    fun soundRefsForWord(html: String, word: String): List<String> {
        val all = soundRefs(html)
        if (all.isEmpty()) return all
        val own = ownSoundRefs(html, all, word)
        return if (own.isEmpty()) all else own + all.filterNot { it in own }
    }

    /**
     * 单词的音频归属：本词有音频为 [SoundOwnership.OWN]；
     * 有归属信息但都属于别的词为 [SoundOwnership.OTHER]；否则无法判断。
     */
    fun soundOwnership(html: String, word: String): SoundOwnership {
        val all = soundRefs(html)
        if (all.isEmpty()) return SoundOwnership.UNKNOWN
        if (ownSoundRefs(html, all, word).isNotEmpty()) return SoundOwnership.OWN
        return if (soundRefsByWord(html).isNotEmpty()) {
            SoundOwnership.OTHER
        } else {
            SoundOwnership.UNKNOWN
        }
    }

    /**
     * 本词自己的 sound:// 引用：title 归属（Cambridge）与引用路径中的单词片段
     * （`fornication__gb_1.mp3`，没有 title 的词典）都算。
     */
    private fun ownSoundRefs(html: String, all: List<String>, word: String): List<String> {
        val normalized = normalizeToken(word)
        if (normalized.isEmpty()) return emptyList()
        val titled = soundRefsByWord(html)
            .filterKeys { normalizeToken(it) == normalized }
            .values
            .flatten()
        val named = all.filter { refMentionsWord(it, normalized) }
        return (titled + named).distinct()
    }

    /** 归属比较用的单词形态：忽略大小写与非字母字符。 */
    private fun normalizeToken(value: String): String =
        value.lowercase(Locale.ROOT).filter { it.isLetter() }

    /** 引用路径中是否出现该单词（忽略大小写与非字母字符）。 */
    private fun refMentionsWord(ref: String, normalizedWord: String): Boolean =
        ref.split(NON_LETTER).any { segment ->
            segment.isNotEmpty() && normalizeToken(segment) == normalizedWord
        }

    /**
     * 按单词归属的书写音标：取音标元素前最近的 title 归属词（Cambridge）
     * 或 headword / runon 标题元素（没有 title 的词典）。
     *
     * 跳转词条的正文属于目标词，派生词（runon）的音标混在其中；
     * 卡片按自己的词头取音标，而不是显示目标主词的。
     */
    fun phoneticsByWord(html: String): Map<String, WordPhonetic> =
        phoneticsByWord(html, elementNodes(html))

    private fun phoneticsByWord(
        html: String,
        nodes: List<ElementNode>,
    ): Map<String, WordPhonetic> {
        val result = LinkedHashMap<String, MutableWordPhonetic>()
        for (element in phoneticElements(html, nodes)) {
            val owner = ownerBefore(html, element.start) ?: continue
            val target = result.getOrPut(owner.lowercase(Locale.ROOT)) { MutableWordPhonetic() }
            val innerText = htmlToText(element.innerHtml)
            val elementAccents =
                accentFromClass(element.classValue) + accentFromHtml(html, element.start)
            val tokens = PHONETIC_TOKEN.findAll(innerText).toList()
            if (tokens.isEmpty()) {
                barePhonetic(innerText)?.let { value -> target.add(value, elementAccents) }
            }
            for (token in tokens) {
                val value = (token.groups[1]?.value ?: token.groups[2]?.value)?.trim()
                    ?.takeIf(::looksLikePhonetic) ?: continue
                val before = innerText.substring(0, token.range.first).takeLast(LABEL_WINDOW)
                val accents = accentFromText(before)?.let(::setOf) ?: elementAccents
                target.add(value, accents)
            }
        }
        return result.mapValues { (_, value) -> value.build() }
    }

    /**
     * 音标元素前最近的归属词：title 前缀（Cambridge）优先，
     * 其次是 headword / runon 标题类元素（没有 title 的词典）。
     *
     * 与 [exampleOwnerBefore] 一样按“开始标签 + 同名标签配对”取文本：
     * 不用带 `.*?` 与反向引用的复杂正则（大词条上容易回溯变慢）。
     */
    private fun ownerBefore(html: String, position: Int): String? {
        val start = (position - OWNER_WINDOW).coerceAtLeast(0)
        val window = html.substring(start, position)
        val titleMatch = TITLE_ATTR.findAll(window).lastOrNull()
        var ownerStart = -1
        var ownerTag = ""
        ANY_OPENING_TAG.findAll(window).forEach { match ->
            val classValue = CLASS_ATTR.find(match.value)?.groupValues?.get(2) ?: return@forEach
            if (HEADWORD_CLASS.containsMatchIn(classValue)) {
                ownerStart = start + match.range.first
                ownerTag = match.groupValues[1].lowercase(Locale.ROOT)
            }
        }
        val headText = if (ownerStart < 0) {
            null
        } else {
            val openingEnd = html.indexOf('>', ownerStart).takeIf { it >= 0 }?.plus(1)
            val end = openingEnd?.let { findElementEnd(html, it, ownerTag) }
            if (openingEnd == null || end == null) {
                null
            } else {
                htmlToText(html.substring(openingEnd, end))
                    .lineSequence()
                    .firstOrNull { it.isNotBlank() }
                    ?.trim()
                    ?.takeIf { it.isNotEmpty() }
            }
        }
        return when {
            titleMatch == null && headText == null -> null
            headText == null -> titleOwner(titleMatch!!.groupValues[1])
            titleMatch == null -> headText
            start + titleMatch.range.first > ownerStart -> titleOwner(titleMatch.groupValues[1])
            else -> headText
        }
    }

    private fun titleOwner(title: String): String? =
        title.substringBefore(':').trim().takeIf { it.isNotEmpty() }

    /**
     * MDict 重定向词条的目标词：正文形如 `@@@LINK=目标词`。
     *
     * 要求标记位于正文开头（允许前面只有 HTML 标签与空白），避免把正常释义中
     * 偶然出现的 `@@@LINK=` 文本误判为重定向；目标词取到行尾或标签前。
     */
    fun redirectTarget(html: String): String? = REDIRECT_TARGET.find(html)
        ?.groupValues?.get(1)?.trim()
        ?.takeIf { it.isNotEmpty() }

    /**
     * 内容筛选口径：词条是否无释义（用于「筛除无释义单词」）。
     *
     * 命中任一条件即判无释义：
     * 1) 含 `@@@LINK=` 重定向标记；
     * 2) 含 `>Refer to<` 一类引用标签；
     * 3) 整个词条正文完全不含中文。
     */
    fun isNoDefinitionArticle(html: String): Boolean {
        if (html.contains("@@@LINK=", ignoreCase = true)) return true
        if (REFER_TO_TAG.containsMatchIn(html)) return true
        return !DefinitionFilter.containsChinese(htmlToText(html))
    }

    fun htmlToText(html: String): String {
        val withoutComments = removeComments(html)
        val withoutNonContent = removeNonContent(withoutComments)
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
    private fun extractPhonetics(
        rawHtml: String,
        plainText: String,
        nodes: List<ElementNode>,
    ): Pair<String?, String?> {
        var uk = findPhonetic(plainText, UK_PHONETIC)
        var us = findPhonetic(plainText, US_PHONETIC)
        if (uk != null && us != null) return uk to us

        val candidates = phoneticCandidates(rawHtml, plainText, nodes)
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
    private fun phoneticCandidates(
        rawHtml: String,
        plainText: String,
        nodes: List<ElementNode>,
    ): List<PhoneticCandidate> {
        val candidates = ArrayList<PhoneticCandidate>()
        phoneticElements(rawHtml, nodes).forEach { element ->
            val classValue = element.classValue
            val innerText = htmlToText(element.innerHtml)
            val elementAccents = accentFromClass(classValue) + accentFromHtml(rawHtml, element.start)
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

    /**
     * 例句只保留英文：去掉“英文 + 中文翻译”中的翻译；纯中文例句丢弃。
     *
     * 与 [splitMixedExample] 不同，这里不要求英文是完整整句：短语例句
     * （`deferential treatment恭敬的对待`）也要保留英文部分。截断后若英文
     * 不以句末标点结尾，则回退到最后一个句末标点（`...passengers.B甲板…`
     * → `...passengers.`），避免把翻译开头的拉丁字母粘进例句。
     */
    private fun englishExample(text: String): String? {
        var value = text.trim().trimStart('·', '•', '-').trim()
        if (value.isEmpty()) return null
        val firstCjk = value.indexOfFirst(::isCjk)
        if (firstCjk >= 0) {
            value = value.substring(0, firstCjk).trim()
            if (value.isNotEmpty() && value.last() !in ".!?") {
                val lastEnd = value.indexOfLast { it in ".!?" }
                if (lastEnd >= 0 && value.substring(lastEnd + 1).trim().length <= 3) {
                    value = value.substring(0, lastEnd + 1)
                }
            }
        }
        if (value.isEmpty() || value.any(::isCjk)) return null
        return value.takeIf { line -> line.any { it.code < 128 && it.isLetter() } }
    }

    /** 已清洗文本是否是可用英文例句：含 ASCII 字母且不含中文。 */
    private fun validEnglish(text: String): Boolean =
        text.any { it.code < 128 && it.isLetter() } && text.none(::isCjk)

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
     * 按同名标签配对删除满足 [shouldRemove] 的元素，兼容元素内部嵌套标签。
     * 返回删除后的 HTML；没有任何匹配时原样返回。
     */
    private fun removeElements(
        html: String,
        shouldRemove: (tag: String, classValue: String?) -> Boolean,
    ): String {
        val deletions = ArrayList<IntRange>()
        var lastEnd = -1
        for (node in elementNodes(html)) {
            if (node.start < lastEnd) continue
            // 未闭合元素与旧实现一样不删除（避免把后文全吞掉）。
            if (!node.closed) continue
            if (!shouldRemove(node.tag, node.classValue)) continue
            deletions += node.start until node.end
            lastEnd = node.end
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

    /**
     * 移除例句区块（class 含 example/examples/sentence/ex 的 ul/ol/dl/div/span/p/li）。
     * 按同名标签配对删除整个元素，兼容例句列表内部嵌套标签。
     */
    private fun stripExampleSections(html: String): String =
        removeElements(html) { _, classValue ->
            classValue != null && EXAMPLE_CLASS.containsMatchIn(classValue)
        }

    /** 移除例句里的中文翻译元素（chn/xt/trans/script 与 gloss/trans 等 class）。 */
    private fun removeTranslationElements(html: String): String =
        removeElements(html) { tag, classValue ->
            tag in TRANSLATION_TAGS ||
                (classValue != null && EXAMPLE_TRANSLATION_CLASS.containsMatchIn(classValue))
        }

    /** 按最窄例句单元提取清洗后的英文例句（卡片与音频映射共用）。 */
    private fun examplesFrom(html: String, ranges: List<ExampleRange>): List<String> =
        ranges.flatMap { range -> unitTexts(html, range) }.distinct()

    /**
     * 例句单元范围：.x/.unx 最细；其次窄例句容器；最后宽容器（内部没有更窄容器时）。
     * [ExampleRange.structured] 表示单元来自 OALDPE 风格的 .x/.unx 文本容器，
     * 需要按它的精确清洗规则生成文本（与词典 JS 的 TTS 文件名 hash 一致）。
     */
    private fun exampleRanges(
        html: String,
        nodes: List<ElementNode> = elementNodes(html),
    ): List<ExampleRange> {
        // 一次扫描供所有 class 共用：避免每个容器都重扫整篇文档。
        val units = ArrayList<ExampleRange>()
        val xElements = rangesOf(nodes, X_CLASS)
        xElements.forEach { element ->
            units += ExampleRange(element.start, element.contentStart, element.end, structured = true)
        }
        rangesOf(nodes, EXAMPLE_TEXT_CLASS).forEach { element ->
            if (xElements.any { it.start >= element.contentStart && it.end <= element.end }) {
                return@forEach
            }
            units += unitRanges(html, nodes, element, structured = false)
        }
        // 宽容器也保留：有些词典把喇叭放在窄容器外面（div.examp 包住 span.eg + 音频），
        // 只靠窄容器拿不到音频。与窄容器重复的单元由 distinctBy 去掉。
        rangesOf(nodes, EXAMPLE_CLASS).forEach { element ->
            units += unitRanges(html, nodes, element, structured = false)
        }
        return units.distinctBy { it.contentStart }
    }

    /** 例句容器 → 单元：列表按 li 拆开，其余整块作为一个单元。 */
    private fun unitRanges(
        html: String,
        nodes: List<ElementNode>,
        element: ElementRange,
        structured: Boolean,
    ): List<ExampleRange> {
        if (element.tag !in LIST_TAGS) {
            return listOf(ExampleRange(element.start, element.contentStart, element.end, structured))
        }
        val units = ArrayList<ExampleRange>()
        var lastEnd = -1
        // 节点按 start 升序：二分到元素起点，只扫元素内部（旧实现每个列表元素都从文档开头遍历）。
        for (index in firstNodeAt(nodes, element.contentStart) until nodes.size) {
            val node = nodes[index]
            if (node.start >= element.end) break
            if (node.tag != "li" || !node.closed || node.start < lastEnd) continue
            // li 内部已有 .x/.unx 时由更细的单元处理，避免生成空白不同的重复文本。
            val content = html.substring(node.contentStart, node.end)
            if (!structured && extractElementRanges(content, X_CLASS).isNotEmpty()) {
                lastEnd = node.end
                continue
            }
            units += ExampleRange(
                position = node.start,
                contentStart = node.contentStart,
                contentEnd = node.end,
                structured = structured,
            )
            lastEnd = node.end
        }
        return units
    }

    /** 第一个 start ≥ [position] 的节点下标（[nodes] 按 start 升序）。 */
    private fun firstNodeAt(nodes: List<ElementNode>, position: Int): Int {
        var low = 0
        var high = nodes.size
        while (low < high) {
            val middle = (low + high).ushr(1)
            if (nodes[middle].start < position) low = middle + 1 else high = middle
        }
        return low
    }

    /** 一个例句单元 → 清洗后的英文文本（可能多条）。 */
    private fun unitTexts(html: String, range: ExampleRange): List<String> {
        val raw = html.substring(range.contentStart, range.contentEnd)
        if (range.structured) {
            return listOfNotNull(oaldpeExampleText(raw).takeIf(::validEnglish))
        }
        return htmlToText(removeTranslationElements(raw)).lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .mapNotNull(::englishExample)
            .distinct()
            .toList()
    }

    /**
     * OALDPE 的 .x/.unx 文本：与 oaldpex.js 的 cleanExampleText 完全一致
     * （只移除 .gloss / chn / script，保留原始空白，再做同样的替换）。
     * 残留中文时返回空串：既保证例句不显示中文，也不会生成错误的 TTS hash。
     */
    private fun oaldpeExampleText(html: String): String {
        val withoutTranslations = removeElements(html) { tag, classValue ->
            tag == "chn" || tag == "script" ||
                (classValue != null && classHasToken(classValue, "gloss"))
        }
        var text = plainText(withoutTranslations)
        text = text.replace("somebody/something", "somebody or something")
            .replace("&", "and")
            .replace("\u200B", "")
        val match = SLASH_WORD.find(text)?.value
        if (match != null) {
            text = match.split('/')
                .map { word -> text.replaceFirst(match, word) }
                .joinToString("\nor ")
        }
        return if (text.any(::isCjk)) "" else text
    }

    /** 纯文本：保留原始空白（对应 jQuery .text()），不折叠、不插换行。 */
    private fun plainText(html: String): String =
        decodeEntities(HTML_TAG.replace(removeNonContent(removeComments(html)), ""))

    /**
     * 线性删除 HTML 注释。
     *
     * 不用 `<--.*?-->` 的惰性正则：真实词典里大量未闭合注释会让每个起点
     * 都扫到文末（O(n²)）。这里每个位置最多扫描一次；未闭合时保留原文。
     */
    private fun removeComments(html: String): String {
        if (!html.contains("<!--")) return html
        val builder = StringBuilder(html.length)
        var copied = 0
        var from = 0
        while (true) {
            val start = html.indexOf("<!--", from)
            if (start < 0) break
            val end = html.indexOf("-->", start + 4)
            if (end < 0) break
            if (start > copied) builder.append(html, copied, start)
            copied = end + 3
            from = copied
        }
        if (copied == 0) return html
        if (copied < html.length) builder.append(html, copied, html.length)
        return builder.toString()
    }

    /**
     * 线性删除 `<script>` / `<style>` 区块。
     *
     * 与旧的惰性正则语义一致（同名标签取最近闭合），但即使存在大量
     * 未闭合的开标签也只做一次全量扫描，不会 O(n²)。
     */
    private fun removeNonContent(html: String): String {
        if (!html.contains("<script", ignoreCase = true) &&
            !html.contains("<style", ignoreCase = true)
        ) {
            return html
        }
        val builder = StringBuilder(html.length)
        var copied = 0
        var searchFrom = 0
        var scriptExhausted = false
        var styleExhausted = false
        while (searchFrom < html.length) {
            val opening = NON_CONTENT_OPEN.find(html, searchFrom) ?: break
            val tag = opening.groupValues[1].lowercase(Locale.ROOT)
            val exhausted = if (tag == "script") scriptExhausted else styleExhausted
            if (exhausted) {
                searchFrom = opening.range.last + 1
                continue
            }
            val closeStart = indexOfClosingTag(html, tag, opening.range.last + 1)
            if (closeStart < 0) {
                // 后面不可能再有同名闭合标签：记住，后续开标签不再重复扫全文。
                if (tag == "script") scriptExhausted = true else styleExhausted = true
                searchFrom = opening.range.last + 1
                continue
            }
            val closeEnd = html.indexOf('>', closeStart)
                .let { if (it < 0) html.length else it + 1 }
            if (opening.range.first > copied) {
                builder.append(html, copied, opening.range.first)
            }
            copied = closeEnd
            searchFrom = closeEnd
        }
        if (copied == 0) return html
        if (copied < html.length) builder.append(html, copied, html.length)
        return builder.toString()
    }

    /** 大小写不敏感地找到 `</tag ...>`（只认真正的闭合标签）。 */
    private fun indexOfClosingTag(html: String, tag: String, from: Int): Int {
        val needle = "</$tag"
        var index = html.indexOf(needle, from, ignoreCase = true)
        while (index >= 0) {
            var cursor = index + needle.length
            while (cursor < html.length && html[cursor].isWhitespace()) cursor++
            if (cursor < html.length && html[cursor] == '>') return index
            index = html.indexOf(needle, index + needle.length, ignoreCase = true)
        }
        return -1
    }

    /** class 属性里是否有某个完整 token（class 以空白分隔）。 */
    private fun classHasToken(classValue: String, token: String): Boolean =
        classValue.split(WHITESPACE_TOKEN).any { it.equals(token, ignoreCase = true) }

    /**
     * 例句单元前最近的词头/派生词标题：用于把 runon 例句排除在主词之外。
     * 找不到返回 null（无法判断时保留）。
     */
    private fun exampleOwnerBefore(html: String, position: Int): String? {
        val windowStart = (position - OWNER_WINDOW).coerceAtLeast(0)
        val window = html.substring(windowStart, position)
        // 只看开标签：整元素正则会被外层容器的惰性匹配吞掉嵌套的派生词标题。
        var ownerStart = -1
        var ownerTag = ""
        ANY_OPENING_TAG.findAll(window).forEach { match ->
            val classValue = CLASS_ATTR.find(match.value)?.groupValues?.get(2) ?: return@forEach
            if (EXAMPLE_OWNER_CLASS.containsMatchIn(classValue)) {
                ownerStart = windowStart + match.range.first
                ownerTag = match.groupValues[1].lowercase()
            }
        }
        if (ownerStart < 0) return null
        val openingEnd = html.indexOf('>', ownerStart).takeIf { it >= 0 }?.plus(1) ?: return null
        val end = findElementEnd(html, openingEnd, ownerTag) ?: return null
        return htmlToText(html.substring(openingEnd, end))
            .lineSequence()
            .firstOrNull { it.isNotBlank() }
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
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

    /**
     * 匹配 class 的元素范围（按同名标签配对，扫描后跳过整个元素）。
     *
     * 逐个扫描开标签：class 不匹配时只前进一个标签，不用惰性正则整段吞掉内容，
     * 避免 `div.entry-body` 之类的包裹元素把嵌套的例句/释义区块排除在扫描之外。
     */
    private fun extractElementRanges(
        html: String,
        classPattern: Regex,
        nodes: List<ElementNode> = elementNodes(html),
    ): List<ElementRange> = rangesOf(nodes, classPattern)

    /** 从已扫描的元素里取 class 匹配的范围（被外层命中元素包住的内层跳过）。 */
    private fun rangesOf(nodes: List<ElementNode>, classPattern: Regex): List<ElementRange> {
        val result = mutableListOf<ElementRange>()
        var lastEnd = -1
        for (node in nodes) {
            // 已被外层命中元素包住：与旧实现“命中后跳过整个元素”一致。
            if (node.start < lastEnd) continue
            if (node.tag !in INDEXED_TAGS || !node.closed) continue
            val classValue = node.classValue ?: continue
            if (!classPattern.containsMatchIn(classValue)) continue
            result += ElementRange(node.start, node.tag, node.contentStart, node.end)
            lastEnd = node.end
        }
        return result
    }

    /** 与 [extractByClass] 相同的扫描顺序，但返回每个匹配元素的内部 HTML。 */
    private fun extractGroupsByClass(
        html: String,
        classPattern: Regex,
        nodes: List<ElementNode> = elementNodes(html),
    ): List<String> =
        extractElementRanges(html, classPattern, nodes).map { html.substring(it.contentStart, it.end) }

    /** 提取 class 匹配 [classPattern] 的元素文本（逐行）。 */
    private fun extractByClass(
        html: String,
        classPattern: Regex,
        nodes: List<ElementNode> = elementNodes(html),
    ): List<String> =
        extractGroupsByClass(html, classPattern, nodes).flatMap { group ->
            htmlToText(group).lineSequence()
                .map { it.trim() }
                .filter { it.isNotEmpty() }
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

    /** 带 class 的元素范围：[contentStart] 为开始标签之后，[end] 为闭合标签之后。 */
    private data class ElementRange(
        val start: Int,
        val tag: String,
        val contentStart: Int,
        val end: Int,
    )

    /** 一次线性扫描得到的元素范围；[closed] 为 false 表示标签没有闭合。 */
    private class ElementNode(
        val start: Int,
        val tag: String,
        val contentStart: Int,
        val end: Int,
        val closed: Boolean,
        val classValue: String?,
    )

    private class OpenElement(
        val start: Int,
        val tag: String,
        val contentStart: Int,
        val classValue: String?,
    )

    /** class 含 phon/pron/ipa 等标记的音标元素。 */
    private class PhoneticElement(
        val start: Int,
        val classValue: String,
        val innerHtml: String,
    )

    /**
     * 音标元素：线性扫描后按 class 过滤，外层命中后跳过被包住的内层
     * （与原来的非重叠正则 findAll 一致）。未闭合元素不参与。
     */
    private fun phoneticElements(
        html: String,
        nodes: List<ElementNode> = elementNodes(html),
    ): List<PhoneticElement> {
        val result = ArrayList<PhoneticElement>()
        var lastEnd = -1
        for (node in nodes) {
            if (node.start < lastEnd) continue
            if (!node.closed || node.tag !in PHONETIC_TAGS) continue
            val classValue = node.classValue ?: continue
            if (!PHONETIC_CLASS.containsMatchIn(classValue)) continue
            result += PhoneticElement(
                start = node.start,
                classValue = classValue,
                innerHtml = html.substring(node.contentStart, node.end),
            )
            lastEnd = node.end
        }
        return result
    }

    /**
     * 单遍扫描全部标签并用栈配对，O(n)。
     *
     * 之前每个候选元素都从自己的开始标签向后找闭合标签：未闭合的标签会让
     * 每次查找都扫到文末（26 万字、2000 个未闭合 div 实测近 7 秒）。
     * 这里每个字符只扫描一次；未闭合元素标记 closed=false，调用方按旧行为跳过。
     */
    private fun elementNodes(html: String): List<ElementNode> {
        val nodes = ArrayList<ElementNode>()
        val stack = ArrayList<OpenElement>()
        var rawTextTag: String? = null

        fun closeTag(tag: String, tokenEnd: Int) {
            val matchIndex = stack.indexOfLast { it.tag == tag }
            if (matchIndex < 0) return
            while (stack.size > matchIndex) {
                val node = stack.removeAt(stack.lastIndex)
                // 只有真正匹配的标签算闭合；被外层标签“顺带”结束的保持未闭合，
                // 与旧实现（找不到自己的闭合标签就跳过）一致，避免把后文吞进元素。
                nodes += ElementNode(
                    start = node.start,
                    tag = node.tag,
                    contentStart = node.contentStart,
                    end = tokenEnd,
                    closed = node.tag == tag,
                    classValue = node.classValue,
                )
            }
        }

        for (match in TAG_TOKEN.findAll(html)) {
            val closing = match.groupValues[1].isNotEmpty()
            val tag = match.groupValues[2].lowercase(Locale.ROOT)
            val tokenEnd = match.range.last + 1
            // script/style 内部是原始文本：里面的 "<div>" 不是元素。
            if (rawTextTag != null) {
                if (closing && tag == rawTextTag) {
                    closeTag(tag, tokenEnd)
                    rawTextTag = null
                }
                continue
            }
            if (closing) {
                closeTag(tag, tokenEnd)
                continue
            }
            val classValue = CLASS_ATTR.find(match.value)?.groupValues?.get(2)
            val selfClosing = match.value.trimEnd().endsWith("/>")
            if (selfClosing || tag in VOID_TAGS) {
                nodes += ElementNode(
                    start = match.range.first,
                    tag = tag,
                    contentStart = tokenEnd,
                    end = tokenEnd,
                    closed = true,
                    classValue = classValue,
                )
                continue
            }
            stack += OpenElement(match.range.first, tag, tokenEnd, classValue)
            if (tag in RAW_TEXT_TAGS) rawTextTag = tag
        }
        while (stack.isNotEmpty()) {
            val node = stack.removeAt(stack.lastIndex)
            nodes += ElementNode(
                start = node.start,
                tag = node.tag,
                contentStart = node.contentStart,
                end = html.length,
                closed = false,
                classValue = node.classValue,
            )
        }
        nodes.sortBy { it.start }
        return nodes
    }

    /** 例句单元范围；[structured] 表示来自 .x/.unx 文本容器。 */
    private data class ExampleRange(
        val position: Int,
        val contentStart: Int,
        val contentEnd: Int,
        val structured: Boolean,
    )

    /** 音标候选及其口音线索（空集合表示尚未判定）。 */
    private data class PhoneticCandidate(
        val value: String,
        val accents: Set<PhoneticAccent>,
    )

    private enum class PhoneticAccent { UK, US }

    /** 一个单词的书写音标（英/美；同一音标时两者相同）。 */
    data class WordPhonetic(val uk: String?, val us: String?)

    /** 音频归属：本词 / 别的词 / 无法判断。 */
    enum class SoundOwnership { OWN, OTHER, UNKNOWN }

    /** 收集一个单词的英/美音标：先到先得，重复的音标元素不覆盖。 */
    private class MutableWordPhonetic {
        private var uk: String? = null
        private var us: String? = null

        fun add(value: String, accents: Set<PhoneticAccent>) {
            if (accents.isEmpty()) {
                if (uk == null) uk = value
                if (us == null) us = value
                return
            }
            if (PhoneticAccent.UK in accents && uk == null) uk = value
            if (PhoneticAccent.US in accents && us == null) us = value
        }

        fun build(): WordPhonetic = WordPhonetic(uk, us)
    }

    /** 非正文区块的开标签；闭合标签由线性扫描配对（见 removeNonContent）。 */
    private val NON_CONTENT_OPEN = Regex(
        "<(script|style)\\b[^>]*>",
        RegexOption.IGNORE_CASE,
    )
    /** 线性元素扫描：引号感知的开始/闭合标签。 */
    private val TAG_TOKEN = Regex(
        "<(/?)([a-z][a-z0-9]*)\\b(?:\"[^\"]*\"|'[^']*'|[^>\"'])*>",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
    )
    /** 空元素：没有闭合标签。 */
    private val VOID_TAGS = setOf(
        "area", "base", "br", "col", "embed", "hr", "img", "input",
        "link", "meta", "param", "source", "track", "wbr",
    )
    /** 内部为原始文本的元素：其中的标签不做元素解析。 */
    private val RAW_TEXT_TAGS = setOf("script", "style")
    /** 可参与 class 范围提取的标签（与旧的开始标签扫描一致）。 */
    private val INDEXED_TAGS = setOf("ul", "ol", "dl", "div", "span", "p", "li")
    /** 任意开始标签（归属词判断用，含 h1 等）。 */
    private val ANY_OPENING_TAG = Regex("<([a-z][a-z0-9]*)\\b[^>]*>", RegexOption.IGNORE_CASE)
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

    // 音标结构化提取：元素范围来自线性扫描（见 phoneticElements），
    // 不再用无界惰性正则（未闭合标签会退化成 O(n²)）。
    private val PHONETIC_TAGS = setOf("span", "div", "p", "font", "i", "em", "b")
    private val PHONETIC_CLASS = Regex("(?:phon|pron|ipa|uk|us|ame|bre)", RegexOption.IGNORE_CASE)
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
    /** OALDPE 的例句文本容器 .x / .unx（要求完整 class token）。 */
    private val X_CLASS = Regex("(?i)(?:^|\\s)(?:x|unx)(?:\\s|$)")
    private val LIST_TAGS = setOf("ul", "ol", "dl")
    /** 例句中的中文翻译元素：标签与 class。 */
    private val TRANSLATION_TAGS = setOf("chn", "xt", "trans", "script")
    private val EXAMPLE_TRANSLATION_CLASS = Regex(
        "(?i)(?:^|[\\s_-])(?:gloss|trans|translation|chinese|chn|meaning)(?:$|[\\s_-])",
    )
    /** 例句归属词：主词头与派生词（runon）标题。 */
    private val EXAMPLE_OWNER_CLASS = Regex(
        "(?i)(?:^|[\\s_-])(?:headword|hw|hwd|runon-title|deriv)(?:$|[\\s_-])",
    )
    /** OALDPE cleanExampleText 的斜杠词展开。 */
    private val SLASH_WORD = Regex("\\b(\\w+(?:/\\w+)+)\\b")
    private val WHITESPACE_TOKEN = Regex("\\s+")
    private const val MIN_MIXED_EXAMPLE_LENGTH = 15
    private val POS_CLASS = Regex("(?i)(?:^|[\\s_-])(pos|part[-_]?of[-_]?speech|word[-_]?class|word[-_]?type)(?:$|[\\s_-])")
    private val EXAMPLE_LABEL = Regex("(?i)^(?:例句|examples?)\\s*[:：]")
    private val POS_LINE = Regex(
        "(?i)^(?:(?:n|v|vt|vi|adj|adv|prep|pron|conj|num|art|int|abbr|aux|det)\\.\\s*)+$",
    )
    private val SOUND_REF = Regex("""sound://([^"'<>\s]+)""")
    /** 带属性的开始标签：在其中找 sound:// 与 title。 */
    private val SOUND_ANCHOR = Regex("<a\\b[^>]*>", RegexOption.IGNORE_CASE)
    private val TITLE_ATTR = Regex("""title\s*=\s*"([^"]*)"""", RegexOption.IGNORE_CASE)
    /** 归属比较时切分引用路径与单词：非字母都算分隔。 */
    private val NON_LETTER = Regex("[^\\p{L}]+")
    private val HEADWORD_CLASS = Regex(
        "(?i)(?:^|[\\s_-])(?:headword|hw|runon-title|w)(?:$|[\\s_-])",
    )
    /** 在音标元素前多远范围内找归属词。 */
    private const val OWNER_WINDOW = 2000
    private val REDIRECT_TARGET = Regex(
        "^\\s*(?:<[^>]+>\\s*)*@@@LINK\\s*=\\s*([^<\\r\\n]+)",
        RegexOption.IGNORE_CASE,
    )

    /** `>Refer to<` 一类标签内引用（大小写与空白不敏感）。 */
    private val REFER_TO_TAG = Regex("(?i)>\\s*refer\\s+to\\s*<")
}
