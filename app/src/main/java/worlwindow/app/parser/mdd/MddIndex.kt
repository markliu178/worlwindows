package worlwindow.app.parser.mdd

import worlwindow.app.parser.mdx.MdxKeyRecord
import worlwindow.app.parser.mdx.MdxParseException
import worlwindow.app.parser.mdx.MdxReader
import worlwindow.app.parser.mdx.MdxStructure
import java.io.InputStream
import java.nio.channels.SeekableByteChannel
import java.util.Locale

/** MDD 文件名到记录块位置的索引；只保存索引，不缓存整个资源文件。 */
class MddIndex internal constructor(
    internal val structure: MdxStructure,
    private val reader: MdxReader,
    private val names: List<String>,
    private val resources: Map<String, ResourceLocation>,
) {
    internal data class ResourceLocation(val offset: Long, val length: Long)

    fun listFiles(): List<String> = names

    internal fun find(name: String): ResourceLocation? = resources[normalizeName(name)]

    internal fun open(channel: SeekableByteChannel, name: String): InputStream? {
        val location = find(name) ?: return null
        return reader.openRecord(channel, structure, location.offset, location.length)
    }

    companion object {
        /** 结构校验：读取并核对文件头、索引块信息与记录块表，不加载文件名。 */
        fun validate(channel: SeekableByteChannel, reader: MdxReader = MdxReader()) {
            reader.readStructure(channel)
        }

        fun read(channel: SeekableByteChannel, reader: MdxReader = MdxReader()): MddIndex {
            val structure = reader.readStructure(channel)
            val keys = reader.readKeys(channel, structure).toList()
            val offsets = keys.map(MdxKeyRecord::offset).distinct().sorted()
            val endByOffset = offsets.mapIndexed { index, offset ->
                offset to (offsets.getOrNull(index + 1) ?: structure.totalRecordsSize)
            }.toMap()
            val resources = mutableMapOf<String, ResourceLocation>()
            keys.forEach { key ->
                val end = endByOffset[key.offset] ?: structure.totalRecordsSize
                if (end < key.offset) throw MdxParseException()
                resources.putIfAbsent(
                    normalizeName(key.word),
                    ResourceLocation(key.offset, end - key.offset),
                )
            }
            return MddIndex(
                structure = structure,
                reader = reader,
                names = keys.map(MdxKeyRecord::word),
                resources = resources,
            )
        }

        fun normalizeName(name: String): String = name
            .trim()
            .replace('/', '\\')
            .trimStart('\\')
            .removePrefix(".\\")
            .lowercase(Locale.ROOT)
    }
}
