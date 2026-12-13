package worlwindow.app.parser

import android.net.Uri

/**
 * MDX 解析器接口。
 *
 * 第 3 层实现：仅支持未加密标准 MDX；解析失败返回错误，不阻断其他词典。
 * 实现必须支持在 IO 线程按块读取，避免大词典长时间阻塞主线程。
 */
interface MdxParser {

    suspend fun readHeader(uri: Uri): MdxHeader

    suspend fun forEachEntry(uri: Uri, onEntry: suspend (MdxEntry) -> Unit)

    suspend fun readArticle(uri: Uri, offset: Long, length: Int): String
}
