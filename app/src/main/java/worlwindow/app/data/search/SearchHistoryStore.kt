package worlwindow.app.data.search

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import worlwindow.app.util.AppConstants
import worlwindow.app.util.WordKey
import java.io.IOException
import java.net.URLDecoder
import java.net.URLEncoder

private val Context.searchHistoryDataStore: DataStore<Preferences> by
    preferencesDataStore(name = "search_history")

/**
 * 搜索历史（需求 三.2）。
 *
 * 最多保存 [AppConstants.MAX_SEARCH_HISTORY] 条，最近一次查询排在最前；
 * 同一单词大小写不敏感去重。使用独立 DataStore，不写入学习设置、不参与备份。
 */
class SearchHistoryStore(context: Context) {

    private val dataStore = context.applicationContext.searchHistoryDataStore

    fun observe(): Flow<List<String>> = dataStore.data
        .catch { error ->
            if (error is IOException) emit(emptyPreferences()) else throw error
        }
        .map { preferences -> decode(preferences[KEY]) }

    /** 记录一次查询：去重后置顶，并裁剪到上限。 */
    suspend fun record(word: String) {
        val display = word.trim()
        if (display.isEmpty()) return
        val key = WordKey.of(display)
        dataStore.edit { preferences ->
            val updated = buildList {
                add(display)
                addAll(decode(preferences[KEY]).filterNot { WordKey.of(it) == key })
            }
            preferences[KEY] = encode(updated.take(AppConstants.MAX_SEARCH_HISTORY))
        }
    }

    /** 单条删除。 */
    suspend fun remove(word: String) {
        val key = WordKey.of(word)
        dataStore.edit { preferences ->
            preferences[KEY] = encode(decode(preferences[KEY]).filterNot { WordKey.of(it) == key })
        }
    }

    /** 一键全部清除。 */
    suspend fun clear() {
        dataStore.edit { preferences -> preferences.remove(KEY) }
    }

    private fun encode(words: List<String>): String = words.joinToString(LINE_SEPARATOR) { word ->
        URLEncoder.encode(word, Charsets.UTF_8.name())
    }

    private fun decode(raw: String?): List<String> {
        if (raw.isNullOrEmpty()) return emptyList()
        return raw.split(LINE_SEPARATOR)
            .mapNotNull { token ->
                runCatching { URLDecoder.decode(token, Charsets.UTF_8.name()) }.getOrNull()
                    ?.takeIf { it.isNotBlank() }
            }
    }

    private companion object {
        const val LINE_SEPARATOR = "\u001E"
        val KEY = stringPreferencesKey("words")
    }
}
