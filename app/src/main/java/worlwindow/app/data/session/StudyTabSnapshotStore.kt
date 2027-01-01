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
import org.json.JSONObject
import java.io.IOException

private val Context.studyTabSnapshotDataStore: DataStore<Preferences> by
    preferencesDataStore(name = "study_tab_snapshot")

/**
 * 学习 Tab 首屏快照：上次刷新成功后书籍卡与统计的展示数据。
 *
 * 冷启动进入学习 Tab 时先用它直接渲染（不等数据库查询、统计与内容检查），
 * 后台刷新回来后再覆盖；避免每次都先闪出“选择学习词典 / 暂无可用词典”占位。
 */
data class StudyTabSnapshot(
    /** 快照保存日期（本地 EpochDay）：跨天后只保留词典与长期统计，当日进度等字段归零。 */
    val dateEpochDay: Long,
    val dictionaryId: String,
    val dictionaryName: String,
    val mdxUri: String,
    val resourceFolderUri: String,
    val priority: Int,
    val entryCount: Long,
    val totalWords: Int,
    val learnedWords: Int,
    val masteredWords: Int,
    val filteredUnlearned: Int,
    val a: Int,
    val b: Int,
    val studyDay: Int,
    val goalCompleted: Boolean,
    val goalWordsEmpty: Boolean,
    /** 筛选统计剩余/总数；-1 表示保存时没有可用统计。 */
    val filterRemaining: Int = -1,
    val filterTotal: Int = -1,
    /** 生成当日队列所用的计划签名（学习计划相关设置 + 词典）：冷启动据此复用当日会话，不重建队列。 */
    val planSignature: String = "",
)

/** 学习 Tab 首屏快照的持久化存储（DataStore 单键 JSON）。 */
class StudyTabSnapshotStore(context: Context) {

    private val dataStore = context.applicationContext.studyTabSnapshotDataStore

    suspend fun read(): StudyTabSnapshot? {
        val preferences = dataStore.data
            .catch { error -> if (error is IOException) emit(emptyPreferences()) else throw error }
            .first()
        val raw = preferences[KEY_SNAPSHOT] ?: return null
        return runCatching { decode(raw) }.getOrNull()
    }

    suspend fun save(snapshot: StudyTabSnapshot) {
        val json = encode(snapshot)
        dataStore.edit { preferences -> preferences[KEY_SNAPSHOT] = json }
    }

    suspend fun clear() {
        dataStore.edit { preferences -> preferences.remove(KEY_SNAPSHOT) }
    }

    private fun encode(snapshot: StudyTabSnapshot): String = JSONObject().apply {
        put("date", snapshot.dateEpochDay)
        put("dictId", snapshot.dictionaryId)
        put("dictName", snapshot.dictionaryName)
        put("mdxUri", snapshot.mdxUri)
        put("folderUri", snapshot.resourceFolderUri)
        put("priority", snapshot.priority)
        put("entryCount", snapshot.entryCount)
        put("total", snapshot.totalWords)
        put("learned", snapshot.learnedWords)
        put("mastered", snapshot.masteredWords)
        put("unlearned", snapshot.filteredUnlearned)
        put("a", snapshot.a)
        put("b", snapshot.b)
        put("studyDay", snapshot.studyDay)
        put("goalCompleted", snapshot.goalCompleted)
        put("goalWordsEmpty", snapshot.goalWordsEmpty)
        put("filterRemaining", snapshot.filterRemaining)
        put("filterTotal", snapshot.filterTotal)
        put("planSignature", snapshot.planSignature)
    }.toString()

    private fun decode(raw: String): StudyTabSnapshot {
        val json = JSONObject(raw)
        return StudyTabSnapshot(
            dateEpochDay = json.optLong("date", 0),
            dictionaryId = json.optString("dictId"),
            dictionaryName = json.optString("dictName"),
            mdxUri = json.optString("mdxUri"),
            resourceFolderUri = json.optString("folderUri"),
            priority = json.optInt("priority", 0),
            entryCount = json.optLong("entryCount", 0),
            totalWords = json.optInt("total", 0),
            learnedWords = json.optInt("learned", 0),
            masteredWords = json.optInt("mastered", 0),
            filteredUnlearned = json.optInt("unlearned", 0),
            a = json.optInt("a", 0),
            b = json.optInt("b", 0),
            studyDay = json.optInt("studyDay", 0),
            goalCompleted = json.optBoolean("goalCompleted", false),
            goalWordsEmpty = json.optBoolean("goalWordsEmpty", false),
            filterRemaining = json.optInt("filterRemaining", -1),
            filterTotal = json.optInt("filterTotal", -1),
            planSignature = json.optString("planSignature"),
        )
    }

    private companion object {
        val KEY_SNAPSHOT = stringPreferencesKey("snapshot")
    }
}
