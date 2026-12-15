package worlwindow.app.parser

import android.net.Uri

/**
 * MDX 解析器接口。
 *
 * 第 3 层实现：仅支持未加密标准 MDX；解析失败返回错误，不阻断其他词典。
 * 实现必须支持在 IO 线程按块读取，避免大词典长时间阻塞主线程。
 *
 * 导入只走 [forEachKey]（仅索引）；正文通过 [readArticles] / [readArticle] 按需读取。
 * [forEachEntry] 保留给需要一次性遍历完整词条的场景（测试、工具）。
 */
interface MdxParser {

    suspend fun readHeader(uri: Uri): MdxHeader

    /** 仅遍历词条索引（单词 + 记录位置），不解压正文、不解析 HTML。 */
    suspend fun forEachKey(uri: Uri, onKey: suspend (MdxKeyLocation) -> Unit)

    suspend fun forEachEntry(uri: Uri, onEntry: suspend (MdxEntry) -> Unit)

    suspend fun readArticle(uri: Uri, offset: Long, length: Int): String

    /** 批量按需读取正文：只解析一次文件头，每条只解压所在记录块。 */
    suspend fun readArticles(uri: Uri, locations: List<MdxKeyLocation>): List<String>
}
