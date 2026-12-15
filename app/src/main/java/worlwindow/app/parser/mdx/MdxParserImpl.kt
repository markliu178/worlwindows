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
import java.nio.channels.SeekableByteChannel

/**
 * 基于 SAF 可随机定位文件描述符的 MDX 解析器。
 *
 * 文件结构信息（头、索引块、记录块表）按 URI 缓存，最多 4 个词典；
 * 按需读取正文时不再重复解析文件头，学习时每张卡的详情读取只有一次记录块解压的开销。
 */
class MdxParserImpl(
    context: Context,
    private val reader: MdxReader = MdxReader(),
) : MdxParser {
    private val appContext = context.applicationContext

    /** URI →（文件大小，结构信息）；文件大小变化（词典文件被替换）时重新解析。 */
    private val structureCache = LinkedHashMap<String, Pair<Long, MdxStructure>>(4, 0.75f, true)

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
            reader.readArticle(channel, structure, offset, length)
        }

    override suspend fun readArticles(uri: Uri, locations: List<MdxKeyLocation>): List<String> =
        withStructure(uri) { channel, structure ->
            reader.readArticles(channel, structure, locations)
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
        const val MAX_CACHED_STRUCTURES = 4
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
