package worlwindow.app.ui.navigation

import android.net.Uri

/** 全局路由表。 */
object Routes {
    const val SEARCH = "search"
    const val STUDY = "study"
    const val WORD_LIST = "word_list"
    const val EXAMPLE = "example"
    const val DICTIONARY = "dictionary"
    const val CARD = "card"
    const val DETAIL = "detail/{word}?dictionaryId={dictionaryId}&origin={origin}"

    const val ARG_WORD = "word"
    const val ARG_DICTIONARY_ID = "dictionaryId"
    const val ARG_ORIGIN = "origin"

    /** 详情手势来源：从学习卡进入时左右滑生效；缺省（查词进入）全部不生效。 */
    const val ORIGIN_STUDY = "study"
    const val ORIGIN_NONE = "none"

    fun detail(
        word: String,
        dictionaryId: String? = null,
        origin: String = ORIGIN_NONE,
    ): String {
        val base = "detail/${Uri.encode(word)}"
        val params = buildList {
            if (!dictionaryId.isNullOrBlank()) {
                add("$ARG_DICTIONARY_ID=${Uri.encode(dictionaryId)}")
            }
            if (origin != ORIGIN_NONE) {
                add("$ARG_ORIGIN=${Uri.encode(origin)}")
            }
        }
        return if (params.isEmpty()) base else "$base?${params.joinToString("&")}"
    }
}
