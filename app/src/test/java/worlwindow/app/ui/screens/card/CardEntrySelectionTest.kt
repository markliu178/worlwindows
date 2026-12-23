package worlwindow.app.ui.screens.card

import org.junit.Assert.assertEquals
import org.junit.Test

class CardEntrySelectionTest {

    @Test
    fun `同一词头有多条词条时选带本词发音的那条`() {
        // 复现 Inversion：语法长文（无音频）在前，名词释义（uk/us 发音）在后，
        // 纯跳转词条排最后（上游通常已剔除，这里仍要排最低）。
        val signals = listOf(
            CardEntrySignals(definitions = 5),
            CardEntrySignals(ownSoundRefs = 2, soundRefs = 2, ownPhonetic = true, definitions = 3),
            CardEntrySignals(redirect = true),
        )
        assertEquals(1, selectCardEntryIndex(signals))
    }

    @Test
    fun `没有发音时优先有音标的词条`() {
        val signals = listOf(
            CardEntrySignals(definitions = 1),
            CardEntrySignals(phonetic = true, definitions = 1),
        )
        assertEquals(1, selectCardEntryIndex(signals))
    }

    @Test
    fun `分数相同保留靠前的词条`() {
        val signals = listOf(
            CardEntrySignals(definitions = 2),
            CardEntrySignals(definitions = 2),
        )
        assertEquals(0, selectCardEntryIndex(signals))
    }

    @Test
    fun `全部为空时退回第一条`() {
        assertEquals(0, selectCardEntryIndex(listOf(CardEntrySignals(), CardEntrySignals())))
    }

    @Test
    fun `空候选返回负一`() {
        assertEquals(-1, selectCardEntryIndex(emptyList()))
    }
}
