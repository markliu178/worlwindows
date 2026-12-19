package worlwindow.app.parser.mdd

import worlwindow.app.parser.mdx.MdxKeyRecord
import worlwindow.app.parser.mdx.MdxParseException
import worlwindow.app.parser.mdx.MdxReader
import worlwindow.app.parser.mdx.MdxStructure
import java.io.InputStream
import java.nio.channels.SeekableByteChannel
import java.util.Locale

/** 单个资源的懒查找结果：确定找到 / 确定不存在 / 无法确定（需回退全量索引）。 */
internal sealed interface ResourceLookup {
    data class Found(val location: MddIndex.ResourceLocation) : ResourceLookup
    data object Missing : ResourceLookup
    data object Unknown : ResourceLookup
}

/** MDD 文件名到记录块位置的索引；只保存索引，不缓存整个资源文件。 */
class MddIndex internal constructor(
    internal val structure: MdxStructure,
    private val reader: MdxReader,
    private val names: List<String>,
    private val resources: Map<String, ResourceLocation>,
) {
    internal data class ResourceLocation(val offset: Long, val length: Long)

    /** 资源名列表（规范化形式：小写、反斜杠分隔、无起始分隔符）。 */
    fun listFiles(): List<String> = names

    internal fun find(name: String): ResourceLocation? = resources[normalizeName(name)]

    /**
     * 精确名失败后的严格近似查找（资源显示兜底）。
     *
     * 规则按可靠性从高到低，只有唯一候选才返回，避免把无关图片/脚本当成目标：
     * 1. 完整路径后缀唯一（同名文件位于某个子目录，或请求多了目录）；
     * 2. 文件名唯一（忽略目录）；
     * 3. 去掉空格/下划线/连字符后词干相同且扩展名相同，唯一；
     * 4. 版本号后缀（`CECSD_01.03.12.css` ↔ `CECSD.css`），唯一。
     *
     * 全量索引已在内存时才调用；懒查找的问题正是没有全局视野。
     */
    internal fun findApproximate(name: String): ResourceLocation? {
        val key = normalizeName(name)
        if (key.isEmpty()) return null
        resources[key]?.let { return it }

        val fileName = key.substringAfterLast('\\')
        if (fileName.isEmpty()) return null
        val extension = fileName.substringAfterLast('.', "")
            .takeIf { fileName.contains('.') }
            .orEmpty()
        val normalizedStem = normalizeStem(fileName.substringBeforeLast('.', fileName))

        val suffixMatches = resources.keys.filter { it.endsWith("\\$key") }
        if (suffixMatches.size == 1) return resources[suffixMatches.first()]

        val sameName = resources.keys.filter { it.substringAfterLast('\\') == fileName }
        if (sameName.size == 1) return resources[sameName.first()]

        if (extension.isNotEmpty()) {
            val stemMatches = resources.keys.filter { candidate ->
                candidate.substringAfterLast('.', "").equals(extension, ignoreCase = true) &&
                    normalizeStem(candidate.substringAfterLast('\\').substringBeforeLast('.', candidate)) ==
                    normalizedStem
            }
            if (stemMatches.size == 1) return resources[stemMatches.first()]

            val versionMatches = resources.keys.filter { candidate ->
                if (!candidate.substringAfterLast('.', "").equals(extension, ignoreCase = true)) {
                    return@filter false
                }
                val candidateStem = normalizeStem(
                    candidate.substringAfterLast('\\').substringBeforeLast('.', candidate),
                )
                isVersionSuffixOf(shorter = candidateStem, longer = normalizedStem) ||
                    isVersionSuffixOf(shorter = normalizedStem, longer = candidateStem)
            }
            if (versionMatches.size == 1) return resources[versionMatches.first()]
        }
        return null
    }

    private fun normalizeStem(value: String): String = value
        .lowercase(Locale.ROOT)
        .filter { it.isLetterOrDigit() }

    private fun isVersionSuffixOf(shorter: String, longer: String): Boolean {
        if (shorter.isEmpty() || longer.length <= shorter.length) return false
        if (!longer.startsWith(shorter)) return false
        val suffix = longer.substring(shorter.length)
        return suffix.all { it.isDigit() || it == '.' || it == '_' || it == '-' }
    }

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
            // names 与 resources 的 key 共用同一批字符串实例：全量索引是内存大户，
            // 不再同时保存“原始名 + 规范化名”两份。
            val names = ArrayList<String>(keys.size)
            keys.forEach { key ->
                val end = endByOffset[key.offset] ?: structure.totalRecordsSize
                if (end < key.offset) throw MdxParseException()
                val normalized = normalizeName(key.word)
                names += normalized
                resources.putIfAbsent(normalized, ResourceLocation(key.offset, end - key.offset))
            }
            return MddIndex(
                structure = structure,
                reader = reader,
                names = names,
                resources = resources,
            )
        }

        /**
         * 不建立全量索引，按词块首尾词二分定位单个资源（与 MDict 读取单个资源的方式一致）。
         *
         * 词块索引可用时只解压 1–2 个词块：
         * - 找到 → [ResourceLookup.Found]；
         * - 名字落在词典首尾范围之外，或检查相邻词块后仍不存在 → [ResourceLookup.Missing]
         *   （调用方不再为“这本 MDD 里没有这个文件”而建立全量索引）；
         * - 词块缺少首尾词（索引损坏后的兜底扫描）→ [ResourceLookup.Unknown]，回退全量索引。
         */
        internal fun findResource(
            channel: SeekableByteChannel,
            reader: MdxReader,
            structure: MdxStructure,
            name: String,
        ): ResourceLookup {
            val target = normalizeName(name)
            val blocks = structure.keyBlocks
            if (target.isEmpty() || blocks.isEmpty()) return ResourceLookup.Unknown
            if (blocks.any { it.firstKey.isEmpty() || it.lastKey.isEmpty() }) {
                return ResourceLookup.Unknown
            }
            if (target < normalizeName(blocks.first().firstKey) ||
                target > normalizeName(blocks.last().lastKey)
            ) {
                return ResourceLookup.Missing
            }


            // 第一个“末词 ≥ target”的词块；排序规则若有细微差异，目标也可能落在相邻块。
            var low = 0
            var high = blocks.lastIndex
            var position = blocks.size
            while (low <= high) {
                val middle = (low + high).ushr(1)
                if (normalizeName(blocks[middle].lastKey) < target) {
                    low = middle + 1
                } else {
                    position = middle
                    high = middle - 1
                }
            }
            if (position > blocks.lastIndex) return ResourceLookup.Missing

            for (candidate in position..minOf(position + 1, blocks.lastIndex)) {
                val records = reader.parseKeyBlock(
                    reader.readKeyBlock(channel, blocks[candidate]),
                    structure,
                )
                val matchIndex = records.indexOfFirst { normalizeName(it.word) == target }
                if (matchIndex < 0) continue
                val offset = records[matchIndex].offset
                // 同一条正文可能被多个名字共享（offset 相同）：长度到“之后”第一个不同 offset 为止。
                val nextOffset = records.drop(matchIndex + 1)
                    .firstOrNull { it.offset != offset }
                    ?.offset
                    ?: firstOffsetOfBlock(channel, reader, structure, candidate + 1)
                    ?: structure.totalRecordsSize
                if (nextOffset < offset) return ResourceLookup.Unknown
                return ResourceLookup.Found(ResourceLocation(offset, nextOffset - offset))
            }
            return ResourceLookup.Missing
        }

        private fun firstOffsetOfBlock(
            channel: SeekableByteChannel,
            reader: MdxReader,
            structure: MdxStructure,
            index: Int,
        ): Long? {
            val block = structure.keyBlocks.getOrNull(index) ?: return null
            return reader.parseKeyBlock(reader.readKeyBlock(channel, block), structure)
                .firstOrNull()
                ?.offset
        }

        fun normalizeName(name: String): String = name
            .trim()
            .replace('/', '\\')
            .trimStart('\\')
            .removePrefix(".\\")
            .lowercase(Locale.ROOT)
    }
}
