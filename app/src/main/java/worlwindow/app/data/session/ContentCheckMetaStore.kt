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
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import java.io.IOException

private val Context.contentCheckMetaDataStore: DataStore<Preferences> by
    preferencesDataStore(name = "content_check_meta")

/**
 * 学习词典内容检查（无释义）元数据：完成标记与内容版本号。
 *
 * 进入学习 Tab 时原本每次都要对整张 entries 表做 `COUNT(*)` 判断是否还有待检查词条、
 * 再做一次全表 `COUNT(*)` 算内容版本，大词典上每次进入都要几百毫秒到数秒。
 * 这里把“某词典在某版本/规模下检查已完成”与内容版本号单独持久化：
 * - 检查完成时写完成标记，之后进入学习 Tab 直接命中标记，不再扫表；
 * - 内容标记写入/清空/词典重导入时递增版本号，筛选统计缓存按版本号失效。
 *
 * 只保存很小的键值 JSON，进程内缓存，写入串行化。
 */
class ContentCheckMetaStore(context: Context) {

    private val dataStore = context.applicationContext.contentCheckMetaDataStore
    private val mutex = Mutex()

    @Volatile
    private var cached: Meta? = null

    /** 该词典在给定签名（版本 + 词条数 + 更新时间）下是否已完成内容检查。 */
    suspend fun isCompleted(dictionaryId: String, signature: String): Boolean =
        meta().completed[dictionaryId] == signature

    /** 记录该词典在当前签名下已完成内容检查。 */
    suspend fun markCompleted(dictionaryId: String, signature: String) {
        update { meta ->
            meta.copy(completed = meta.completed + (dictionaryId to signature))
        }
    }

    /** 词典被重新导入/删除/失败：清掉该词典的完成标记并推进内容版本。 */
    suspend fun invalidateDictionary(dictionaryId: String) {
        update { meta ->
            meta.copy(
                revision = meta.revision + 1,
                completed = meta.completed - dictionaryId,
            )
        }
    }

    /** 清空全部词条检查结论（口径升级）：清空全部完成标记并推进内容版本。 */
    suspend fun resetAll() {
        update { meta -> Meta(revision = meta.revision + 1) }
    }

    /** 词条检查标记发生变化：只推进内容版本，让筛选统计缓存失效。 */
    suspend fun bumpRevision() {
        update { meta -> meta.copy(revision = meta.revision + 1) }
    }

    /** 内容版本号（筛选统计缓存签名的一部分）。 */
    suspend fun revision(): Long = meta().revision

    private suspend fun meta(): Meta = cached ?: mutex.withLock {
        cached ?: read().also { cached = it }
    }

    private suspend fun update(transform: (Meta) -> Meta): Meta = mutex.withLock {
        val current = cached ?: read()
        val next = transform(current)
        write(next)
        cached = next
        next
    }

    private suspend fun read(): Meta {
        val preferences = dataStore.data
            .catch { error -> if (error is IOException) emit(emptyPreferences()) else throw error }
            .first()
        val raw = preferences[KEY_META] ?: return Meta()
        return runCatching {
            val json = JSONObject(raw)
            val completedJson = json.optJSONObject("completed")
            val completed = mutableMapOf<String, String>()
            if (completedJson != null) {
                for (key in completedJson.keys()) {
                    completed[key] = completedJson.optString(key)
                }
            }
            Meta(
                revision = json.optLong("revision", 0),
                completed = completed,
            )
        }.getOrDefault(Meta())
    }

    private suspend fun write(meta: Meta) {
        val json = JSONObject().apply {
            put("revision", meta.revision)
            put(
                "completed",
                JSONObject().apply {
                    meta.completed.forEach { (key, value) -> put(key, value) }
                },
            )
        }.toString()
        dataStore.edit { preferences -> preferences[KEY_META] = json }
    }

    private data class Meta(
        val revision: Long = 0,
        val completed: Map<String, String> = emptyMap(),
    )

    private companion object {
        val KEY_META = stringPreferencesKey("meta")
    }
}
