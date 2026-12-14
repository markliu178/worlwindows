package worlwindow.app.data.session

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import worlwindow.app.engine.StudyMode
import java.io.IOException

private val Context.studySessionDataStore: DataStore<Preferences> by
    preferencesDataStore(name = "study_session_cache")

/** 缓存的学习会话：队列与当前卡（需求 六.8–6.9）。 */
data class CachedStudySession(
    /** 缓存生成日期（本地 EpochDay）。 */
    val dateEpochDay: Long,
    val dictionaryId: String,
    val mode: StudyMode,
    /** 队列按顺序缓存；[currentIndex] 指向当前卡。 */
    val queueWords: List<String>,
    val currentIndex: Int,
)

/**
 * 学习会话缓存（需求 六.8–6.9，第 5 层）。
 *
 * 返回键退出学习时保存队列与当前卡；杀进程后可恢复缓存队列与当前卡；
 * 跨 00:00 缓存作废（自动清理），由调用方触发结算。
 */
class StudySessionCache(context: Context) {

    private val dataStore = context.applicationContext.studySessionDataStore

    /** 缓存日期（用于 UI 判断缓存是否属于今天）。 */
    fun observeDate(): Flow<Long?> = dataStore.data
        .catch { error -> if (error is IOException) emit(emptyPreferences()) else throw error }
        .map { preferences -> preferences[KEY_DATE] }

    /** 保存队列与当前卡（返回键退出学习 / 中断时调用）。 */
    suspend fun save(session: CachedStudySession) {
        val maxIndex = (session.queueWords.size - 1).coerceAtLeast(0)
        dataStore.edit { preferences ->
            preferences[KEY_DATE] = session.dateEpochDay
            preferences[KEY_DICTIONARY] = session.dictionaryId
            preferences[KEY_MODE] = session.mode.name
            preferences[KEY_QUEUE] = session.queueWords.joinToString(SEPARATOR)
            preferences[KEY_INDEX] = session.currentIndex.coerceIn(0, maxIndex)
        }
    }

    /**
     * 恢复缓存：仅当缓存属于 [todayEpochDay]、词典一致且队列非空时有效；
     * 跨 00:00 的缓存作废并清除（需求 六.9）。
     */
    suspend fun restore(todayEpochDay: Long, dictionaryId: String): CachedStudySession? {
        val preferences = dataStore.data
            .catch { error -> if (error is IOException) emit(emptyPreferences()) else throw error }
            .first()
        val date = preferences[KEY_DATE] ?: return null
        if (date != todayEpochDay || preferences[KEY_DICTIONARY] != dictionaryId) {
            clear()
            return null
        }
        val queue = decode(preferences[KEY_QUEUE])
        if (queue.isEmpty()) return null
        val mode = preferences[KEY_MODE]
            ?.let { value -> runCatching { StudyMode.valueOf(value) }.getOrNull() }
            ?: return null
        return CachedStudySession(
            dateEpochDay = date,
            dictionaryId = dictionaryId,
            mode = mode,
            queueWords = queue,
            currentIndex = (preferences[KEY_INDEX] ?: 0).coerceIn(0, queue.size - 1),
        )
    }

    /** 清空缓存（完成、跨日作废、结算后由调用方决定）。 */
    suspend fun clear() {
        dataStore.edit { preferences ->
            preferences.remove(KEY_DATE)
            preferences.remove(KEY_DICTIONARY)
            preferences.remove(KEY_MODE)
            preferences.remove(KEY_QUEUE)
            preferences.remove(KEY_INDEX)
        }
    }

    /** wordKey 已归一化（去空白、小写），不含换行，可安全以换行拼接。 */
    private fun decode(raw: String?): List<String> =
        raw?.split(SEPARATOR)?.filter { it.isNotBlank() } ?: emptyList()

    private companion object {
        const val SEPARATOR = "\n"
        val KEY_DATE = longPreferencesKey("date_epoch_day")
        val KEY_DICTIONARY = stringPreferencesKey("dictionary_id")
        val KEY_MODE = stringPreferencesKey("mode")
        val KEY_QUEUE = stringPreferencesKey("queue_words")
        val KEY_INDEX = intPreferencesKey("current_index")
    }
}
