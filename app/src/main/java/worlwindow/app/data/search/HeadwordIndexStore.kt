package worlwindow.app.data.search

import android.content.Context
import worlwindow.app.domain.search.HeadwordIndex
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream

/**
 * 词头索引的磁盘缓存（对应词悦的 `.cidx`）。
 *
 * 索引按“词典 id + 词条数 + 词典更新时间”命名：重新导入/删除词典后旧文件
 * 自然不会命中，并在下次保存时清理。文件放在 `cacheDir`，系统可随时回收，
 * 丢失只会导致下次重新构建，不影响正确性。
 */
class HeadwordIndexStore(context: Context) {

    private val directory = File(context.applicationContext.cacheDir, DIRECTORY)

    @Synchronized
    fun load(dictionaryId: String, entryCount: Long, updatedAt: Long): HeadwordIndex? {
        val file = fileFor(dictionaryId, entryCount, updatedAt)
        if (!file.isFile) return null
        return runCatching {
            DataInputStream(BufferedInputStream(FileInputStream(file))).use { input ->
                HeadwordIndex.readFrom(input)
            }
        }.getOrNull()
    }

    @Synchronized
    fun save(dictionaryId: String, entryCount: Long, updatedAt: Long, index: HeadwordIndex) {
        runCatching {
            directory.mkdirs()
            val target = fileFor(dictionaryId, entryCount, updatedAt)
            val temp = File(directory, target.name + ".tmp")
            DataOutputStream(BufferedOutputStream(FileOutputStream(temp))).use(index::writeTo)
            if (!temp.renameTo(target)) {
                temp.delete()
                return
            }
            pruneStale(dictionaryId, target)
        }
    }

    private fun fileFor(dictionaryId: String, entryCount: Long, updatedAt: Long): File =
        File(directory, "${sanitize(dictionaryId)}-$entryCount-$updatedAt.idx")

    /** 同一词典只保留最新签名；总量超限时按最后修改时间淘汰最旧的索引。 */
    private fun pruneStale(dictionaryId: String, keep: File) {
        val prefix = sanitize(dictionaryId) + "-"
        directory.listFiles()?.forEach { file ->
            if (file.isFile && file.name.startsWith(prefix) && file.name != keep.name) {
                file.delete()
            }
        }
        val files = directory.listFiles()
            ?.filter { it.isFile && it.name != keep.name }
            ?.sortedBy { it.lastModified() }
            ?: return
        var total = keep.length() + files.sumOf { it.length() }
        for (file in files) {
            if (total <= MAX_TOTAL_BYTES) break
            total -= file.length()
            file.delete()
        }
    }

    private fun sanitize(value: String): String = value.replace(Regex("[^A-Za-z0-9._-]"), "_")

    private companion object {
        const val DIRECTORY = "headword-index"
        const val MAX_TOTAL_BYTES = 256L * 1024 * 1024
    }
}
