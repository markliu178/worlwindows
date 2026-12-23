package worlwindow.app.audio

import worlwindow.app.data.settings.Accent
import java.security.MessageDigest

/**
 * OALDPE 预生成 TTS 例句音频的命名规则。
 *
 * 词典 JS（oaldpex.js 的 setupExampleLocalPronTTS）用清洗后例句文本的
 * SHA-256（UTF-8，小写十六进制）拼出 `<hash>_uk.mp3` / `<hash>_us.mp3`，
 * 文件存放在 oaldpex.3.mdd。这里用同一规则在 Kotlin 侧复现，
 * 不执行 JS 也能把例句与 MDD 音频对应起来。
 */
object LocalTtsAudio {

    /** 例句文本的 SHA-256（小写十六进制）。 */
    fun hash(text: String): String = MessageDigest.getInstance("SHA-256")
        .digest(text.toByteArray(Charsets.UTF_8))
        .joinToString("") { byte ->
            (byte.toInt() and 0xFF).toString(16).padStart(2, '0')
        }

    /** 目标口音优先的候选音频名（缺失时回退另一口音）。 */
    fun candidates(text: String, accent: Accent): List<String> {
        val hash = hash(text)
        val uk = "${hash}_uk.mp3"
        val us = "${hash}_us.mp3"
        return when (accent) {
            Accent.BRITISH -> listOf(uk, us)
            Accent.AMERICAN -> listOf(us, uk)
        }
    }
}
