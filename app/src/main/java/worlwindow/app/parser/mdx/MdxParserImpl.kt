package worlwindow.app.parser.mdx

import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import worlwindow.app.parser.MdxEntry
import worlwindow.app.parser.MdxHeader
import worlwindow.app.parser.MdxParser
import java.nio.channels.SeekableByteChannel

/** 基于 SAF 可随机定位文件描述符的 MDX 解析器。 */
class MdxParserImpl(
    context: Context,
    private val reader: MdxReader = MdxReader(),
) : MdxParser {
    private val appContext = context.applicationContext

    override suspend fun readHeader(uri: Uri): MdxHeader = withContext(Dispatchers.IO) {
        withMdictChannel(appContext, uri, reader::readHeader)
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
        withContext(Dispatchers.IO) {
            withMdictChannel(appContext, uri) { channel ->
                reader.readArticle(channel, offset, length)
            }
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
