package worlwindow.app.audio

import org.junit.Assert.assertEquals
import org.junit.Test
import worlwindow.app.data.settings.Accent

/** 预生成 TTS 例句音频的命名规则（与 oaldpex.js 的 cleanExampleText + SHA-256 一致）。 */
class LocalTtsAudioTest {

    @Test
    fun `saloon 例句 hash 与词典 JS 生成的文件名一致`() {
        // 来自实际日志：sound://74b95ad0…_us.mp3、sound://35b806dc…_us.mp3
        assertEquals(
            "74b95ad0096f4a608f82bef2fbc34799a91e2d8eae9a8c52c2e5a561eb857acd",
            LocalTtsAudio.hash("a four-door saloon"),
        )
        assertEquals(
            "35b806dc7166fddd0bf7df9215a9fc9f13ec929a94022c2a2299c0d058ac036c",
            LocalTtsAudio.hash("The cowboy died in a fight in a saloon."),
        )
    }

    @Test
    fun `目标口音优先且缺失时回退`() {
        val uk = "74b95ad0096f4a608f82bef2fbc34799a91e2d8eae9a8c52c2e5a561eb857acd_uk.mp3"
        val us = "74b95ad0096f4a608f82bef2fbc34799a91e2d8eae9a8c52c2e5a561eb857acd_us.mp3"

        assertEquals(
            listOf(uk, us),
            LocalTtsAudio.candidates("a four-door saloon", Accent.BRITISH),
        )
        assertEquals(
            listOf(us, uk),
            LocalTtsAudio.candidates("a four-door saloon", Accent.AMERICAN),
        )
    }
}
