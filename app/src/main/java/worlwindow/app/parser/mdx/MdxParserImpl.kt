package worlwindow.app.parser.mdx

import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import worlwindow.app.parser.MdxEntry
import worlwindow.app.parser.MdxHeader
import worlwindow.app.parser.MdxKeyLocation
import worlwindow.app.parser.MdxParser
import worlwindow.app.util.AppLog
import java.nio.channels.SeekableByteChannel

/**
 * 基于 SAF 可随机定位文件描述符的 MDX 解析器。
 *
 * 文件结构信息（头、索引块、记录块表）按 URI 缓存，最多 8 个词典；
 * 按需读取正文时不再重复解析文件头，学习时每张卡的详情读取只有一次记录块解压的开销。
 * 正文按记录位置做有上限的 LRU 缓存：详情页“解析内容 + 读取原文渲染”不会解压两次。
 */
class MdxParserImpl(
    context: Context,
    private val reader: MdxReader = MdxReader(),
) : MdxParser {
    private val appContext = context.applicationContext

    /** URI →（文件大小，结构信息）；文件大小变化（词典文件被替换）时重新解析。 */
    private val structureCache = LinkedHashMap<String, Pair<Long, MdxStructure>>(8, 0.75f, true)

    /**
     * 词条正文缓存（按 URI + 记录位置）。
     *
     * 详情页会先按需解析内容、再读取同一段原文渲染 HTML；不缓存就会对同一条记录
     * 解压两次。连续查同一个词、或解析后立即渲染时都能直接命中。
     */
    private val articleCache = LinkedHashMap<String, String>(32, 0.75f, true)
    private var articleCacheChars = 0L

    /** 内存紧张时释放结构与正文缓存；下次使用时按需重建。 */
    override fun clearCaches() {
        synchronized(structureCache) { structureCache.clear() }
        synchronized(articleCache) {
            articleCache.clear()
            articleCacheChars = 0L
        }
    }

    override suspend fun readHeader(uri: Uri): MdxHeader = withStructure(uri) { _, structure ->
        structure.header
    }

    override suspend fun forEachKey(uri: Uri, onKey: suspend (MdxKeyLocation) -> Unit) {
        withContext(Dispatchers.IO) {
            withMdictChannel(appContext, uri) { channel ->
                val keys = reader.readKeyLocations(channel).iterator()
                while (keys.hasNext()) {
                    onKey(keys.next())
                }
            }
        }
    }

    override suspend fun forEachEntry(uri: Uri, onEntry: suspend (MdxEntry) -> Unit) {
        withContext(Dispatchers.IO) {
            withMdictChannel(appContext, uri) { channel ->
                val entries = reader.readEntries(channel).iterator()
                while (entries.hasNext()) {
                    onEntry(entries.next())
                }
            }
        }
    }

    override suspend fun readArticle(uri: Uri, offset: Long, length: Int): String =
        withStructure(uri) { channel, structure ->
            readArticleCached(uri, channel, structure, offset, length)
        }

    override suspend fun readArticles(uri: Uri, locations: List<MdxKeyLocation>): List<String> =
        withStructure(uri) { channel, structure ->
            locations.map { location ->
                readArticleCached(uri, channel, structure, location.offset, location.length)
            }
        }

    override suspend fun findKeyLocations(uri: Uri, word: String): List<MdxKeyLocation> =
        withStructure(uri) { channel, structure ->
            reader.findKeyLocations(channel, structure, word)
        }

    /** 带 LRU 缓存的单条正文读取（多线程并发访问，缓存需同步）。 */
    private fun readArticleCached(
        uri: Uri,
        channel: SeekableByteChannel,
        structure: MdxStructure,
        offset: Long,
        length: Int,
    ): String {
        // 结构信息随文件大小重建：把它的身份放进 key，词典文件被替换后不会命中旧正文。
        val key = "$uri|${System.identityHashCode(structure)}|$offset|$length"
        synchronized(articleCache) { articleCache[key] }?.let { return it }
        val article = reader.readArticle(channel, structure, offset, length)
        synchronized(articleCache) {
            // 并发读取同一词条时可能已被其他线程写入：按差值维护总字符数。
            articleCache.put(key, article)?.let { previous ->
                articleCacheChars -= previous.length
            }
            articleCacheChars += article.length
            // 按总字符数淘汰最久未用的条目，避免几条超大词条常驻内存。
            val eldest = articleCache.entries.iterator()
            while (articleCacheChars > MAX_CACHED_ARTICLE_CHARS && eldest.hasNext()) {
                val entry = eldest.next()
                if (entry.key == key && articleCache.size == 1) break
                articleCacheChars -= entry.value.length
                eldest.remove()
            }
        }
        return article
    }

    /** 打开文件并取得（缓存的）结构信息；结构信息为只读，可跨线程共享。 */
    private suspend fun <T> withStructure(
        uri: Uri,
        block: (SeekableByteChannel, MdxStructure) -> T,
    ): T = withContext(Dispatchers.IO) {
        val key = uri.toString()
        withMdictChannel(appContext, uri) { channel ->
            val fileSize = channel.size()
            val cached = synchronized(structureCache) { structureCache[key] }
                ?.takeIf { it.first == fileSize }
                ?.second
            val structure = cached ?: reader.readStructure(channel).also { parsed ->
                // 词典格式差异（加密标记、索引兜底扫描）在日志里留痕，便于排查导入问题。
                AppLog.i(
                    "MDX",
                    "解析 ${uri.lastPathSegment}: entries=${parsed.header.entryCount} " +
                        "encoding=${parsed.encoding} encrypted=${parsed.encrypted} " +
                        "keyIndexScanned=${parsed.keyIndexScanned} keyBlocks=${parsed.keyBlocks.size} " +
                        "recordBlocks=${parsed.recordBlocks.size}",
                )
                synchronized(structureCache) {
                    structureCache[key] = fileSize to parsed
                    while (structureCache.size > MAX_CACHED_STRUCTURES) {
                        structureCache.remove(structureCache.keys.first())
                    }
                }
            }
            block(channel, structure)
        }
    }

    private companion object {
        /** 结构信息较小，覆盖用户常查的多本词典，避免反复解析文件头与索引块。 */
        const val MAX_CACHED_STRUCTURES = 8

        /** 正文缓存总字符上限（约 8MB）：足够覆盖多个详情页，又不至于常驻大词条。 */
        const val MAX_CACHED_ARTICLE_CHARS = 4_000_000L
    }
}

internal inline fun <T> withMdictChannel(
    context: Context,
    uri: Uri,
    block: (SeekableByteChannel) -> T,
): T {
    val descriptor = context.contentResolver.openFileDescriptor(uri, "r")
        ?: throw MdxParseException()
    return ParcelFileDescriptor.AutoCloseInputStream(descriptor).use { input ->
        block(input.channel)
    }
}

internal fun openMdictInput(
    context: Context,
    uri: Uri,
): ParcelFileDescriptor.AutoCloseInputStream {
    val descriptor = context.contentResolver.openFileDescriptor(uri, "r")
        ?: throw MdxParseException()
    return ParcelFileDescriptor.AutoCloseInputStream(descriptor)
}
