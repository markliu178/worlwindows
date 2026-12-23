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

    /** 美式口音常见标记（uss/ams 为 OALDPE 例句音频）。 */
    val US_MARKERS = setOf("us", "ame", "ga", "uss", "ams")

    /** 英式口音常见标记（gbs/brs 为 OALDPE 例句音频）。 */
    val UK_MARKERS = setOf("uk", "bre", "br", "rp", "gb", "gbs", "brs")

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

    /**
     * 同一音频的候选名，目标口音优先：
     *
     * - 预生成 TTS：`<sha256>_uk.mp3` / `<sha256>_us.mp3`；
     * - OALDPE 官方例句：`__gbs_` / `__brs_`（英）与 `__uss_` / `__ams_`（美）。
     *
     * 只识别这两种明确的命名，其它词典（真人录音）原样返回，不改动它们的发音。
     */
    fun prefer(name: String, accent: Accent): List<String> {
        TTS_NAME.matchEntire(name)?.let { match ->
            val uk = "${match.groupValues[1]}_uk.mp3"
            val us = "${match.groupValues[1]}_us.mp3"
            return when (accent) {
                Accent.BRITISH -> listOf(uk, us)
                Accent.AMERICAN -> listOf(us, uk)
            }.distinct()
        }
        OALDPE_EXAMPLE.matchEntire(name)?.let { match ->
            val prefix = match.groupValues[1]
            val suffix = match.groupValues[3]
            val ukMarkers = listOf("gbs", "brs")
            val usMarkers = listOf("uss", "ams")
            val (preferred, fallback) = when (accent) {
                Accent.BRITISH -> ukMarkers to usMarkers
                Accent.AMERICAN -> usMarkers to ukMarkers
            }
            return (preferred.map { "$prefix$it$suffix" } + name +
                fallback.map { "$prefix$it$suffix" }).distinct()
        }
        return listOf(name)
    }

    /** 预生成 TTS 音频名：64 位小写十六进制 + _uk/_us.mp3。 */
    private val TTS_NAME = Regex("(?i)^([0-9a-f]{64})_(?:uk|us)\\.mp3$")

    /** OALDPE 官方例句音频名：前缀 + __gbs/brs/uss/ams + 序号 + 扩展名。 */
    private val OALDPE_EXAMPLE = Regex("(?i)^(.*__)(gbs|brs|uss|ams)(_\\d+\\.[a-z0-9]+)$")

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
