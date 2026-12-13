package worlwindow.app.ui.navigation

import android.net.Uri

/** 全局路由表。 */
object Routes {
    const val SEARCH = "search"
    const val STUDY = "study"
    const val DICTIONARY = "dictionary"
    const val CARD = "card"
    const val DETAIL = "detail/{word}"

    const val ARG_WORD = "word"

    fun detail(word: String): String = "detail/${Uri.encode(word)}"
}
