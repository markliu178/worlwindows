package worlwindow.app.ui.navigation

import android.net.Uri

/** 全局路由表。 */
object Routes {
    const val SEARCH = "search"
    const val STUDY = "study"
    const val DICTIONARY = "dictionary"
    const val CARD = "card"
    const val DETAIL = "detail/{word}?dictionaryId={dictionaryId}"

    const val ARG_WORD = "word"
    const val ARG_DICTIONARY_ID = "dictionaryId"

    fun detail(word: String, dictionaryId: String? = null): String =
        if (dictionaryId.isNullOrBlank()) {
            "detail/${Uri.encode(word)}"
        } else {
            "detail/${Uri.encode(word)}?dictionaryId=${Uri.encode(dictionaryId)}"
        }
}
