package worlwindow.app.data.session

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException

/** 单本词典的筛选统计（只存数值；名称展示时按词典 id 取最新名字）。 */
data class CachedDictionaryStats(
    val dictionaryId: String,
    val remaining: Int,
    val total: Int,
    val everVeryFamiliar: Int,
    /** 有学习进度的不同单词数。 */
    val learned: Int = 0,
    /** 已掌握的不同单词数。 */
    val mastered: Int = 0,
    /** 通过筛选且从未学过的不同单词数。 */
    val filteredUnlearned: Int = 0,
)

/** 一次筛选统计的结果与它对应的设置签名。 */
data class FilterStatsSnapshot(
    val signature: String,
    val stats: List<CachedDictionaryStats>,
)

private val Context.filterStatsDataStore: DataStore<Preferences> by
    preferencesDataStore(name = "filter_stats_cache")

/**
 * 智能筛选统计缓存。
 *
 * 统计需要对每本词典的全部单词 + 全部学习进度做一次过滤，大词典时很慢。
 * 这里按“筛选设置 + 词典集合”的签名持久化结果：进入学习 Tab 直接读缓存，
 * 只有用户改了筛选条目（或导入/删除词典）才重新计算（需求：不要每次启动都筛选）。
 * 学习后数字可能过期，可在学习页手动“重新统计”。
 */
class FilterStatsCache(context: Context) {

    private val dataStore = context.applicationContext.filterStatsDataStore

    suspend fun read(): FilterStatsSnapshot? {
        val preferences = dataStore.data
            .catch { error -> if (error is IOException) emit(emptyPreferences()) else throw error }
            .first()
        val signature = preferences[KEY_SIGNATURE] ?: return null
        val json = preferences[KEY_STATS] ?: return null
        return runCatching {
            FilterStatsSnapshot(signature, decode(json))
        }.getOrNull()
    }

    suspend fun save(signature: String, stats: List<CachedDictionaryStats>) {
        dataStore.edit { preferences ->
            preferences[KEY_SIGNATURE] = signature
            preferences[KEY_STATS] = encode(stats)
        }
    }

    suspend fun clear() {
        dataStore.edit { preferences -> preferences.clear() }
    }

    private fun encode(stats: List<CachedDictionaryStats>): String =
        JSONArray().apply {
            stats.forEach { stat ->
                put(
                    JSONObject().apply {
                        put("id", stat.dictionaryId)
                        put("remaining", stat.remaining)
                        put("total", stat.total)
                        put("x", stat.everVeryFamiliar)
                        put("learned", stat.learned)
                        put("mastered", stat.mastered)
                        put("filteredUnlearned", stat.filteredUnlearned)
                    },
                )
            }
        }.toString()

    private fun decode(json: String): List<CachedDictionaryStats> {
        val array = JSONArray(json)
        return buildList {
            for (index in 0 until array.length()) {
                val item = array.optJSONObject(index) ?: continue
                val id = item.optString("id").takeIf { it.isNotBlank() } ?: continue
                add(
                    CachedDictionaryStats(
                        dictionaryId = id,
                        remaining = item.optInt("remaining"),
                        total = item.optInt("total"),
                        everVeryFamiliar = item.optInt("x"),
                        learned = item.optInt("learned"),
                        mastered = item.optInt("mastered"),
                        filteredUnlearned = item.optInt("filteredUnlearned"),
                    ),
                )
            }
        }
    }

    private companion object {
        val KEY_SIGNATURE = stringPreferencesKey("signature")
        val KEY_STATS = stringPreferencesKey("stats")
    }
}
