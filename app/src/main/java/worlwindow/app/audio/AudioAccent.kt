package worlwindow.app.audio

import worlwindow.app.data.settings.Accent
import java.util.Locale

/**
 * 音频资源名的口音标记识别与排序（音标发音、全局发音库共用）。
 *
 * 标记既可能出现在文件名（`apple_us.mp3`），也可能出现在目录名
 * （`uk_pron/ukphone028.mp3`），因此目录名与文件名一起参与识别；
 * 文件名首个词是单词本身，不当作标记（避免单词 us / br 被误判）。
 */
internal object AudioAccent {

    /** 美式口音常见标记。 */
    val US_MARKERS = setOf("us", "ame", "ga")

    /** 英式口音常见标记。 */
    val UK_MARKERS = setOf("uk", "bre", "br", "rp", "gb")

    fun markers(accent: Accent): Set<String> = when (accent) {
        Accent.BRITISH -> UK_MARKERS
        Accent.AMERICAN -> US_MARKERS
    }

    fun other(accent: Accent): Accent = when (accent) {
        Accent.BRITISH -> Accent.AMERICAN
        Accent.AMERICAN -> Accent.BRITISH
    }

    /** 资源名是否带指定口音标记。 */
    fun matches(name: String, accent: Accent): Boolean =
        markerTokens(name).any { it in markers(accent) }

    /** 资源名是否带任一口音标记（英式或美式）。 */
    fun hasClassified(name: String): Boolean =
        markerTokens(name).any { it in UK_MARKERS || it in US_MARKERS }

    /**
     * 全局发音候选词：先卡片头词，再跳转后的目标词。
     *
     * 全局发音库按头词索引；跟随关联后目标词可能查不到音频，
     * 因此保留原词优先并去重。
     */
    fun globalWordCandidates(wordKey: String, pronounceWord: String): List<String> =
        listOf(wordKey, pronounceWord)
            .map { it.trim().lowercase(Locale.ROOT) }
            .filter { it.isNotEmpty() }
            .distinct()

    /**
     * 按口音排序发音候选：目标口音优先，其次无标记，最后另一口音
     * （目标口音缺失时也播放，而不是静音）。
     */
    fun order(refs: List<String>, accent: Accent): List<String> {
        val matching = refs.filter { matches(it, accent) }
        val neutral = refs.filter { !hasClassified(it) }
        val other = refs.filter { hasClassified(it) && !matches(it, accent) }
        return (matching + neutral + other).distinct()
    }

    /** 口音标记词：全部目录名 + 文件名去掉首个词（单词本身）。 */
    private fun markerTokens(name: String): List<String> {
        val normalized = name.trim().replace('/', '\\').lowercase(Locale.ROOT)
        val segments = normalized.split('\\').filter { it.isNotEmpty() }
        if (segments.isEmpty()) return emptyList()
        val directories = segments.dropLast(1).flatMap(::tokenize)
        val fileName = tokenize(segments.last()).drop(1)
        return directories + fileName
    }

    private fun tokenize(value: String): List<String> =
        value.split(WORD_BOUNDARY).filter { it.isNotEmpty() }

    private val WORD_BOUNDARY = Regex("[^a-z]+")
}
