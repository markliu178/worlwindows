package worlwindow.app.parser.mdx

import org.anarres.lzo.LzoAlgorithm
import org.anarres.lzo.LzoLibrary
import org.anarres.lzo.lzo_uintp
import worlwindow.app.parser.MdxEntry
import worlwindow.app.parser.MdxHeader
import worlwindow.app.parser.MdxKeyLocation
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.SeekableByteChannel
import java.nio.charset.Charset
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.zip.Adler32
import java.util.zip.DataFormatException
import java.util.zip.Inflater
import kotlin.math.min

/**
 * 可识别的 MDict 解析失败。
 *
 * [reason] 为具体的失败原因（如“词块头校验和不匹配”），供日志与界面提示；
 * 缺省时保持原有“解析失败”文案。
 */
class MdxParseException(
    val reason: String? = null,
    cause: Throwable? = null,
) : IOException(reason ?: "解析失败", cause)

internal data class MdxStyleSheet(val prefix: String, val suffix: String)

internal data class KeyBlockInfo(
    val compressedOffset: Long,
    val compressedSize: Int,
    val decompressedSize: Int,
    /** 本块首/末词条（来自词块索引），用于按名字二分定位；索引损坏兜底扫描时为空。 */
    val firstKey: String = "",
    val lastKey: String = "",
)

internal data class RecordBlockInfo(
    val compressedOffset: Long,
    val compressedSize: Int,
    val decompressedOffset: Long,
    val decompressedSize: Int,
)

internal data class MdxStructure(
    val header: MdxHeader,
    val encoding: Charset,
    val numberWidth: Int,
    val keyBlocks: List<KeyBlockInfo>,
    val recordBlocks: List<RecordBlockInfo>,
    val totalRecordsSize: Long,
    val styleSheets: Map<Int, MdxStyleSheet>,
    /** 文件头 Encrypted 标记；0 未加密。仅作诊断，不参与拒绝判定。 */
    val encrypted: Int = 0,
    /** 词块索引不可读，已按词块流边界顺序扫描重建。 */
    val keyIndexScanned: Boolean = false,
)

internal data class MdxKeyRecord(val word: String, val offset: Long)

/**
 * 标准未加密 MDict 二进制读取器。
 *
 * 布局与 GoldenDict 的 MdictParser 一致：数值按大端读取；2.0 使用 8 字节数值，
 * 词条块内先存记录偏移再存以零结尾的词条文本；压缩块统一带 8 字节类型与校验头。
 * 读取过程最多持有一个压缩块和一个解压块，避免把完整词典载入内存。
 */
class MdxReader {

    fun readHeader(channel: SeekableByteChannel): MdxHeader = readStructure(channel).header

    fun readEntries(channel: SeekableByteChannel): Sequence<MdxEntry> = sequence {
        val structure = readStructure(channel)
        val keys = readKeys(channel, structure).iterator()
        if (!keys.hasNext()) return@sequence

        openRecord(channel, structure, 0, structure.totalRecordsSize).use { records ->
            var recordPosition = 0L
            var current = keys.next()
            while (true) {
                if (current.offset < recordPosition) throw MdxParseException()
                val sameOffsetKeys = mutableListOf(current)
                var next: MdxKeyRecord? = null
                while (keys.hasNext()) {
                    val candidate = keys.next()
                    if (candidate.offset == current.offset) {
                        sameOffsetKeys += candidate
                    } else {
                        next = candidate
                        break
                    }
                }

                val endOffset = next?.offset ?: structure.totalRecordsSize
                val length = checkedLength(endOffset - current.offset)
                skipFully(records, current.offset - recordPosition)
                val articleBytes = readFully(records, length)
                recordPosition = endOffset
                val rawHtml = decodeArticle(articleBytes, structure)
                sameOffsetKeys.forEach { key ->
                    yield(
                        MdxArticleParser.parse(
                            word = key.word,
                            rawHtml = rawHtml,
                            articleOffset = key.offset,
                            articleLength = length,
                        ),
                    )
                }

                current = next ?: break
            }
        }
    }

    fun readArticle(
        channel: SeekableByteChannel,
        offset: Long,
        length: Int,
    ): String {
        val structure = readStructure(channel)
        return readArticle(channel, structure, offset, length)
    }

    /** 已持有结构信息时的单条正文读取（调用方缓存 [MdxStructure]，避免重复解析文件头）。 */
    internal fun readArticle(
        channel: SeekableByteChannel,
        structure: MdxStructure,
        offset: Long,
        length: Int,
    ): String {
        val bytes = openRecord(channel, structure, offset, length.toLong()).use { input ->
            readFully(input, length)
        }
        return decodeArticle(bytes, structure)
    }

    /** 批量正文读取：只解析一次文件头，并按记录位置升序共享已解压的记录块。 */
    internal fun readArticles(
        channel: SeekableByteChannel,
        structure: MdxStructure,
        locations: List<MdxKeyLocation>,
    ): List<String> {
        if (locations.isEmpty()) return emptyList()
        val results = arrayOfNulls<String>(locations.size)
        // 按文件位置升序读取，记录块只解压一次；结果仍按调用方传入的顺序返回。
        val order = locations.indices.sortedBy { locations[it].offset }
        openRecord(channel, structure, 0, structure.totalRecordsSize).use { records ->
            var position = 0L
            var lastOffset = -1L
            var lastLength = -1
            var lastArticle: String? = null
            for (index in order) {
                val location = locations[index]
                if (location.offset == lastOffset && location.length == lastLength) {
                    results[index] = lastArticle
                    continue
                }
                if (location.offset < position) throw MdxParseException()
                skipFully(records, location.offset - position)
                val article = decodeArticle(readFully(records, location.length), structure)
                position = location.offset + location.length
                lastOffset = location.offset
                lastLength = location.length
                lastArticle = article
                results[index] = article
            }
        }
        return results.map { it ?: throw MdxParseException() }
    }

    /**
     * 仅读取词条索引（不解压记录块、不解析 HTML）：依次给出单词、记录偏移与记录长度。
     * 记录长度 = 下一个不同偏移（或记录区末尾）− 当前偏移，与 [readEntries] 的正文切分一致。
     */
    fun readKeyLocations(channel: SeekableByteChannel): Sequence<MdxKeyLocation> = sequence {
        val structure = readStructure(channel)
        val keys = readKeys(channel, structure).iterator()
        if (!keys.hasNext()) return@sequence

        var current = keys.next()
        while (true) {
            val groupOffset = current.offset
            val words = ArrayList<String>(1)
            var next: MdxKeyRecord? = null
            while (true) {
                if (current.offset != groupOffset) {
                    next = current
                    break
                }
                words += current.word
                if (!keys.hasNext()) break
                current = keys.next()
            }
            val end = next?.offset ?: structure.totalRecordsSize
            if (end < groupOffset) throw MdxParseException()
            val length = checkedLength(end - groupOffset)
            words.forEach { word ->
                yield(MdxKeyLocation(word = word, offset = groupOffset, length = length))
            }
            if (next == null) break
            current = next
        }
    }

    internal fun readKeys(
        channel: SeekableByteChannel,
        structure: MdxStructure,
    ): Sequence<MdxKeyRecord> = sequence {
        structure.keyBlocks.forEach { block ->
            val bytes = readCompressedBlock(
                channel = channel,
                offset = block.compressedOffset,
                compressedSize = block.compressedSize,
                decompressedSize = block.decompressedSize,
            )
            parseKeyBlock(bytes, structure).forEach { yield(it) }
        }
    }

    internal fun openRecord(
        channel: SeekableByteChannel,
        structure: MdxStructure,
        offset: Long,
        length: Long,
    ): InputStream {
        if (offset < 0 || length < 0 || offset > structure.totalRecordsSize - length) {
            throw MdxParseException()
        }
        return RecordInputStream(channel, structure.recordBlocks, offset, length)
    }

    internal fun readStructure(channel: SeekableByteChannel): MdxStructure {
        try {
            channel.position(0)
            val headerSize = checkedInt(readUnsignedInt(channel, ByteOrder.BIG_ENDIAN), MAX_HEADER_SIZE)
            val headerBytes = readFully(channel, headerSize)
            val expectedHeaderChecksum = readUnsignedInt(channel, ByteOrder.LITTLE_ENDIAN)
            checkAdler32(headerBytes, expectedHeaderChecksum)

            val attributes = parseAttributes(
                String(headerBytes, StandardCharsets.UTF_16LE).trimEnd('\u0000'),
            )
            val version = attributes["GeneratedByEngineVersion"]?.toDoubleOrNull()
                ?: attributes["RequiredEngineVersion"]?.toDoubleOrNull()
                ?: throw MdxParseException("文件头缺少引擎版本")
            if (version <= 0.0) throw MdxParseException("引擎版本无效: $version")
            // Encrypted 标记只说明来源词典的加密状态：很多转换后的词典仍保留该标记，
            // 但词条索引/正文实际可读（MDict、词悦、GoldenDict 都不据此拒绝）。
            // 这里只记录，真正的加密由后续块的校验和/解压失败来判定。
            val encrypted = attributes["Encrypted"]?.toIntOrNull() ?: 0

            val encoding = normalizeEncoding(attributes["Encoding"])
            val numberWidth = if (version >= 2.0) 8 else 4
            val keyHeaderSize = numberWidth * if (version >= 2.0) 5 else 4
            val keyHeader = readFully(channel, keyHeaderSize)
            val keyHeaderBuffer = ByteBuffer.wrap(keyHeader).order(ByteOrder.BIG_ENDIAN)
            val keyBlockCount = checkedCount(readNumber(keyHeaderBuffer, numberWidth))
            val entryCount = readNumber(keyHeaderBuffer, numberWidth)
            val keyInfoDecompressedSize = if (version >= 2.0) {
                checkedInt(readNumber(keyHeaderBuffer, numberWidth), MAX_BLOCK_SIZE)
            } else {
                0
            }
            val keyInfoSize = checkedInt(readNumber(keyHeaderBuffer, numberWidth), MAX_BLOCK_SIZE)
            val keyBlocksSize = readNumber(keyHeaderBuffer, numberWidth)
            if (version >= 2.0) {
                checkAdler32(
                    keyHeader,
                    readUnsignedInt(channel, ByteOrder.BIG_ENDIAN),
                    "词块头校验和不匹配",
                )
            }
            if (entryCount < 0 || entryCount > Int.MAX_VALUE || keyBlocksSize < 0) {
                throw MdxParseException("词块头数值无效: entryCount=$entryCount keyBlocksSize=$keyBlocksSize")
            }

            val keyInfoOffset = channel.position()
            val compressedKeyInfo = readFully(channel, keyInfoSize)
            val keyBlocksOffset = keyInfoOffset + keyInfoSize
            var keyIndexScanned = false
            val keyBlocks = try {
                val keyInfo = if (version >= 2.0) {
                    // Encrypted 含 0x02：词块索引块被加密（MDict 的固定算法，无需口令），
                    // 先解密再解压；校验和仍是明文 key info 的 Adler32，由 decompressBlock 验证。
                    val prepared = if (encrypted and ENCRYPT_KEY_INFO_MASK != 0) {
                        decryptKeyBlockInfo(compressedKeyInfo)
                    } else {
                        compressedKeyInfo
                    }
                    decompressBlock(prepared, keyInfoDecompressedSize)
                } else {
                    compressedKeyInfo
                }
                parseKeyBlockInfo(
                    bytes = keyInfo,
                    count = keyBlockCount,
                    numberWidth = numberWidth,
                    encoding = encoding,
                    version = version,
                    blocksOffset = keyBlocksOffset,
                )
            } catch (error: MdxParseException) {
                // 少数词典（典型是转换后仍保留 Encrypted 标记的）词块索引被加密或损坏，
                // 但词块本身仍是标准压缩流（MDict、词悦可直接使用）。按 zlib 流边界
                // 顺序扫描词块，重建块信息，效果与主流阅读器一致。
                keyIndexScanned = true
                scanKeyBlockInfo(channel, keyBlocksOffset, keyBlockCount)
            }
            if (keyBlocks.sumOf { it.compressedSize.toLong() } != keyBlocksSize) {
                throw MdxParseException(
                    "词块大小不一致: 索引=${keyBlocks.sumOf { it.compressedSize.toLong() }} 头部=$keyBlocksSize",
                )
            }

            val recordHeaderOffset = keyBlocksOffset + keyBlocksSize
            ensureRange(channel, recordHeaderOffset, numberWidth * 4L)
            channel.position(recordHeaderOffset)
            // 整段读入后再解析：记录块可达数万个，逐个数调用 channel.read 会在
            // SAF/FUSE 上放大成几十万次小 IO（实测结构解析要数百毫秒到数秒）。
            val recordHeaderBuffer = ByteBuffer.wrap(readFully(channel, numberWidth * 4))
                .order(ByteOrder.BIG_ENDIAN)
            val recordBlockCount = checkedCount(readNumber(recordHeaderBuffer, numberWidth))
            readNumber(recordHeaderBuffer, numberWidth) // 词条总数，与词条块头重复。
            val recordInfoSize = readNumber(recordHeaderBuffer, numberWidth)
            val recordBlocksSize = readNumber(recordHeaderBuffer, numberWidth)
            if (recordInfoSize != recordBlockCount.toLong() * numberWidth * 2L || recordBlocksSize < 0) {
                throw MdxParseException(
                    "记录块表头无效: count=$recordBlockCount infoSize=$recordInfoSize blocksSize=$recordBlocksSize",
                )
            }
            val recordsOffset = recordHeaderOffset + numberWidth * 4L + recordInfoSize
            ensureRange(channel, recordsOffset, recordBlocksSize)

            val recordInfoBuffer = ByteBuffer
                .wrap(readFully(channel, checkedInt(recordInfoSize, MAX_BLOCK_SIZE)))
                .order(ByteOrder.BIG_ENDIAN)
            val recordBlocks = ArrayList<RecordBlockInfo>(recordBlockCount)
            var compressedOffset = recordsOffset
            var decompressedOffset = 0L
            repeat(recordBlockCount) {
                val compressedSize = checkedInt(readNumber(recordInfoBuffer, numberWidth), MAX_BLOCK_SIZE)
                val decompressedSize = checkedInt(readNumber(recordInfoBuffer, numberWidth), MAX_BLOCK_SIZE)
                if (compressedSize <= 8 || decompressedSize < 0) {
                    throw MdxParseException(
                        "记录块 $it 大小无效: compressed=$compressedSize decompressed=$decompressedSize",
                    )
                }
                recordBlocks += RecordBlockInfo(
                    compressedOffset = compressedOffset,
                    compressedSize = compressedSize,
                    decompressedOffset = decompressedOffset,
                    decompressedSize = decompressedSize,
                )
                compressedOffset += compressedSize
                decompressedOffset += decompressedSize
            }
            if (compressedOffset - recordsOffset != recordBlocksSize) {
                throw MdxParseException(
                    "记录块总大小不一致: 计算=${compressedOffset - recordsOffset} 头部=$recordBlocksSize",
                )
            }

            val title = attributes["Title"]
                ?.takeUnless { it.isBlank() || it == "Title (No HTML code allowed)" }
                ?.let(MdxArticleParser::htmlToText)
                ?.ifBlank { null }
                ?: "MDict"
            return MdxStructure(
                header = MdxHeader(
                    title = title,
                    description = attributes["Description"]?.let(MdxArticleParser::htmlToText),
                    entryCount = entryCount.toInt(),
                ),
                encoding = encoding,
                numberWidth = numberWidth,
                keyBlocks = keyBlocks,
                recordBlocks = recordBlocks,
                totalRecordsSize = decompressedOffset,
                styleSheets = parseStyleSheets(attributes["StyleSheet"]),
                encrypted = encrypted,
                keyIndexScanned = keyIndexScanned,
            )
        } catch (error: MdxParseException) {
            throw error
        } catch (error: Exception) {
            throw MdxParseException(cause = error)
        }
    }

    /**
     * 解密词块索引块（Encrypted 含 0x02）。
     *
     * 与 mdict-analysis `_mdx_decrypt`、词悦 dict_reader `fastDecrypt` 完全一致：
     * key = RIPEMD128(block[4..8] + 95 36 00 00)，块头 8 字节保留，只变换负载。
     */
    private fun decryptKeyBlockInfo(block: ByteArray): ByteArray {
        if (block.size < 8) throw MdxParseException("词块索引过短")
        val key = Ripemd128.hash(
            block.copyOfRange(4, 8) + byteArrayOf(0x95.toByte(), 0x36, 0x00, 0x00),
        )
        val result = block.copyOf()
        var previous = 0x36
        for (index in 0 until result.size - 8) {
            val position = index + 8
            val byte = result[position].toInt() and 0xff
            var decoded = ((byte shr 4) or (byte shl 4)) and 0xff
            decoded = decoded xor previous xor (index and 0xff) xor
                (key[index % key.size].toInt() and 0xff)
            previous = byte
            result[position] = decoded.toByte()
        }
        return result
    }

    private fun parseKeyBlockInfo(
        bytes: ByteArray,
        count: Int,
        numberWidth: Int,
        encoding: Charset,
        version: Double,
        blocksOffset: Long,
    ): List<KeyBlockInfo> {
        val cursor = ByteCursor(bytes)
        val blocks = ArrayList<KeyBlockInfo>(count)
        var compressedOffset = blocksOffset
        val isVersion2 = version >= 2.0
        val isUtf16 = isUtf16(encoding)
        while (cursor.hasRemaining()) {
            if (blocks.size >= count) throw MdxParseException()
            cursor.skip(numberWidth) // 当前块词条数，仅用于块索引，实际解析时逐条校验。
            val boundaryKeys = ArrayList<String>(2)
            repeat(2) {
                val textSize = if (isVersion2) cursor.readUnsignedShort() else cursor.readUnsignedByte()
                val terminatorSize = if (isVersion2) 1 else 0
                val textBytes = if (isUtf16) textSize * 2 else textSize
                boundaryKeys += String(bytes, cursor.position, textBytes, encoding)
                cursor.skip(textBytes + if (isUtf16) terminatorSize * 2 else terminatorSize)
            }
            val compressedSize = checkedInt(cursor.readNumber(numberWidth), MAX_BLOCK_SIZE)
            val decompressedSize = checkedInt(cursor.readNumber(numberWidth), MAX_BLOCK_SIZE)
            if (compressedSize <= 8 || decompressedSize < 0) throw MdxParseException()
            blocks += KeyBlockInfo(
                compressedOffset = compressedOffset,
                compressedSize = compressedSize,
                decompressedSize = decompressedSize,
                firstKey = boundaryKeys[0],
                lastKey = boundaryKeys[1],
            )
            compressedOffset += compressedSize
        }
        if (blocks.size != count) throw MdxParseException()
        return blocks
    }

    /**
     * 词块索引不可读时的兜底：从 [blocksOffset] 起按 zlib 流边界顺序扫描 [count] 个词块，
     * 重建每个块的压缩偏移、压缩大小与解压后大小。
     *
     * 每个词块的 8 字节块头仍是明文（类型 + 明文校验和），只有块索引被加密/损坏；
     * 因此可以逐块解压到流结束来确定边界。仅支持 zlib 压缩块（最常见的 2.0 格式）。
     */
    private fun scanKeyBlockInfo(
        channel: SeekableByteChannel,
        blocksOffset: Long,
        count: Int,
    ): List<KeyBlockInfo> {
        val blocks = ArrayList<KeyBlockInfo>(count)
        var position = blocksOffset
        repeat(count) { index ->
            channel.position(position)
            val header = ByteBuffer.wrap(readFully(channel, 8)).order(ByteOrder.BIG_ENDIAN)
            val type = header.int
            if (type != BLOCK_TYPE_ZLIB) {
                throw MdxParseException(
                    "词块索引不可读，且第 $index 个词块类型不支持顺序扫描: 0x%08x".format(type),
                )
            }
            val (payloadSize, decompressedSize) = scanZlibBlock(channel)
            blocks += KeyBlockInfo(
                compressedOffset = position,
                compressedSize = payloadSize + 8,
                decompressedSize = decompressedSize,
            )
            position += payloadSize + 8L
        }
        return blocks
    }

    /** 从当前位置（块头之后）读一个 zlib 流到结束，返回压缩负载长度与解压后长度。 */
    private fun scanZlibBlock(channel: SeekableByteChannel): Pair<Int, Int> {
        val inflater = Inflater()
        val input = ByteArray(SCAN_CHUNK_SIZE)
        val output = ByteArray(SCAN_CHUNK_SIZE)
        try {
            while (!inflater.finished()) {
                if (inflater.needsInput()) {
                    val read = channel.read(ByteBuffer.wrap(input))
                    if (read <= 0) throw MdxParseException("词块顺序扫描意外结束")
                    inflater.setInput(input, 0, read)
                }
                val produced = inflater.inflate(output)
                if (produced == 0 && !inflater.finished() && !inflater.needsInput()) {
                    throw MdxParseException("词块顺序扫描解压失败")
                }
            }
            if (inflater.bytesRead > Int.MAX_VALUE || inflater.bytesWritten > Int.MAX_VALUE) {
                throw MdxParseException("词块顺序扫描结果过大")
            }
            return inflater.bytesRead.toInt() to inflater.bytesWritten.toInt()
        } catch (error: DataFormatException) {
            throw MdxParseException("词块顺序扫描解压失败", error)
        } finally {
            inflater.end()
        }
    }

    /** 读取并解压一个词块（按名字二分查找时只解压命中的块）。 */
    internal fun readKeyBlock(channel: SeekableByteChannel, block: KeyBlockInfo): ByteArray =
        readCompressedBlock(
            channel = channel,
            offset = block.compressedOffset,
            compressedSize = block.compressedSize,
            decompressedSize = block.decompressedSize,
        )

    internal fun parseKeyBlock(bytes: ByteArray, structure: MdxStructure): List<MdxKeyRecord> {
        val cursor = ByteCursor(bytes)
        val result = mutableListOf<MdxKeyRecord>()
        val utf16 = isUtf16(structure.encoding)
        while (cursor.hasRemaining()) {
            val recordOffset = cursor.readNumber(structure.numberWidth)
            if (recordOffset < 0 || recordOffset > structure.totalRecordsSize) throw MdxParseException()
            val textStart = cursor.position
            if (utf16) {
                while (cursor.remaining() >= 2) {
                    if (bytes[cursor.position] == 0.toByte() && bytes[cursor.position + 1] == 0.toByte()) break
                    cursor.skip(2)
                }
                if (cursor.remaining() < 2) throw MdxParseException()
            } else {
                while (cursor.hasRemaining() && bytes[cursor.position] != 0.toByte()) cursor.skip(1)
                if (!cursor.hasRemaining()) throw MdxParseException()
            }
            val textEnd = cursor.position
            val word = String(bytes, textStart, textEnd - textStart, structure.encoding)
            cursor.skip(if (utf16) 2 else 1)
            result += MdxKeyRecord(word = word, offset = recordOffset)
        }
        return result
    }

    /**
     * 按词条名（折叠比较：忽略大小写与首尾空白）在词块索引上二分定位记录。
     *
     * 与 MddIndex 的资源查找相同：只解压命中的 1–2 个词块，不建立全量索引。
     * 同名词条（多义项 / 共用正文）全部返回；词块缺少首尾词
     * （索引损坏后的兜底扫描）时无法二分，返回空列表。
     */
    internal fun findKeyLocations(
        channel: SeekableByteChannel,
        structure: MdxStructure,
        word: String,
    ): List<MdxKeyLocation> {
        val target = foldKey(word)
        if (target.isEmpty()) return emptyList()
        val blocks = structure.keyBlocks
        if (blocks.isEmpty()) return emptyList()
        if (blocks.any { it.firstKey.isEmpty() || it.lastKey.isEmpty() }) return emptyList()
        if (target < foldKey(blocks.first().firstKey) ||
            target > foldKey(blocks.last().lastKey)
        ) {
            return emptyList()
        }

        // 第一个“末词 ≥ target”的词块；排序规则若有细微差异，目标也可能落在相邻块。
        var low = 0
        var high = blocks.lastIndex
        var position = blocks.size
        while (low <= high) {
            val middle = (low + high).ushr(1)
            if (foldKey(blocks[middle].lastKey) < target) {
                low = middle + 1
            } else {
                position = middle
                high = middle - 1
            }
        }
        if (position > blocks.lastIndex) return emptyList()

        // 前后各多查一块：词条大小写排序与折叠比较不一致时，目标可能落在相邻块。
        val first = maxOf(0, position - 1)
        val last = minOf(position + 1, blocks.lastIndex)
        for (candidate in first..last) {
            val records = parseKeyBlock(readKeyBlock(channel, blocks[candidate]), structure)
            val matches = records.withIndex().filter { foldKey(it.value.word) == target }
            if (matches.isEmpty()) continue
            return matches.map { (index, record) ->
                val end = nextDifferentOffset(channel, structure, records, index, candidate + 1)
                if (end < record.offset) throw MdxParseException()
                MdxKeyLocation(
                    word = record.word,
                    offset = record.offset,
                    length = checkedLength(end - record.offset),
                )
            }
        }
        return emptyList()
    }

    /** 记录之后第一个不同的偏移（同一条正文可能被多个名字共享）；跨词块时继续向后找。 */
    private fun nextDifferentOffset(
        channel: SeekableByteChannel,
        structure: MdxStructure,
        records: List<MdxKeyRecord>,
        index: Int,
        nextBlock: Int,
    ): Long {
        val offset = records[index].offset
        records.drop(index + 1).firstOrNull { it.offset != offset }?.let { return it.offset }
        var block = nextBlock
        while (block < structure.keyBlocks.size) {
            val blockRecords =
                parseKeyBlock(readKeyBlock(channel, structure.keyBlocks[block]), structure)
            blockRecords.firstOrNull { it.offset != offset }?.let { return it.offset }
            if (blockRecords.isEmpty()) break
            block++
        }
        return structure.totalRecordsSize
    }

    private fun foldKey(value: String): String = value.trim().lowercase(Locale.ROOT)


    private fun decodeArticle(bytes: ByteArray, structure: MdxStructure): String {
        val article = String(bytes, structure.encoding)
            .trimEnd('\u0000')
            .removePrefix("\uFEFF")
        return substituteStyleSheets(article, structure.styleSheets)
    }

    private fun readCompressedBlock(
        channel: SeekableByteChannel,
        offset: Long,
        compressedSize: Int,
        decompressedSize: Int,
    ): ByteArray {
        ensureRange(channel, offset, compressedSize.toLong())
        channel.position(offset)
        return decompressBlock(readFully(channel, compressedSize), decompressedSize)
    }

    private fun decompressBlock(block: ByteArray, expectedSize: Int): ByteArray {
        if (block.size <= 8 || expectedSize < 0) throw MdxParseException()
        val header = ByteBuffer.wrap(block, 0, 8).order(ByteOrder.BIG_ENDIAN)
        val type = header.int
        val checksum = header.int.toLong() and 0xffffffffL
        val payloadSize = block.size - 8
        val output = when (type) {
            0x00000000 -> {
                if (payloadSize != expectedSize) throw MdxParseException()
                block.copyOfRange(8, block.size)
            }
            0x01000000 -> decompressLzo(block, expectedSize)
            0x02000000 -> decompressZlib(block, expectedSize)
            else -> throw MdxParseException()
        }
        checkAdler32(output, checksum)
        return output
    }

    private fun decompressLzo(block: ByteArray, expectedSize: Int): ByteArray {
        val output = ByteArray(expectedSize)
        val outputLength = lzo_uintp()
        outputLength.value = expectedSize
        val result = LzoLibrary.getInstance()
            .newDecompressor(LzoAlgorithm.LZO1X, null)
            .decompress(block, 8, block.size - 8, output, 0, outputLength)
        if (result != 0 || outputLength.value != expectedSize) throw MdxParseException()
        return output
    }

    private fun decompressZlib(block: ByteArray, expectedSize: Int): ByteArray {
        val inflater = Inflater()
        inflater.setInput(block, 8, block.size - 8)
        val output = ByteArray(expectedSize)
        try {
            var position = 0
            while (position < expectedSize && !inflater.finished()) {
                val count = inflater.inflate(output, position, expectedSize - position)
                if (count == 0) {
                    if (inflater.needsInput() || inflater.needsDictionary()) throw MdxParseException()
                }
                position += count
            }
            if (position != expectedSize || !inflater.finished()) throw MdxParseException()
            return output
        } catch (error: DataFormatException) {
            throw MdxParseException("zlib 解压失败", error)
        } finally {
            inflater.end()
        }
    }

    private fun parseStyleSheets(value: String?): Map<Int, MdxStyleSheet> {
        if (value.isNullOrBlank()) return emptyMap()
        val lines = value.split(STYLE_LINE_BREAK)
        val result = mutableMapOf<Int, MdxStyleSheet>()
        var index = 0
        while (index + 2 < lines.size) {
            val id = lines[index].toIntOrNull()
            if (id != null) result[id] = MdxStyleSheet(lines[index + 1], lines[index + 2])
            index += 3
        }
        return result
    }

    private fun substituteStyleSheets(article: String, styles: Map<Int, MdxStyleSheet>): String {
        if (styles.isEmpty() || !article.contains('`')) return article
        val matcher = STYLE_REFERENCE.find(article) ?: return article
        val result = StringBuilder(article.length)
        var position = 0
        var endStyle = ""
        var currentMatch: MatchResult? = matcher
        while (currentMatch != null) {
            val match = currentMatch
            result.append(article, position, match.range.first)
            val style = match.groupValues[1].toIntOrNull()?.let(styles::get)
            if (style != null) {
                result.append(endStyle).append(style.prefix)
                endStyle = style.suffix
            } else {
                result.append(endStyle)
                endStyle = ""
            }
            position = match.range.last + 1
            currentMatch = STYLE_REFERENCE.find(article, position)
        }
        result.append(article, position, article.length).append(endStyle)
        return result.toString()
    }

    private fun normalizeEncoding(value: String?): Charset {
        val normalized = when (value?.trim()?.uppercase(Locale.ROOT)) {
            null, "", "UTF-16" -> "UTF-16LE"
            "GBK", "GB2312" -> "GB18030"
            else -> value.trim()
        }
        return try {
            Charset.forName(normalized)
        } catch (error: Exception) {
            throw MdxParseException("不支持的编码: $normalized", error)
        }
    }

    private fun parseAttributes(header: String): Map<String, String> =
        HEADER_ATTRIBUTE.findAll(header).map { match ->
            match.groupValues[1] to decodeXmlEntities(match.groupValues[3])
        }.toMap()

    private fun decodeXmlEntities(value: String): String {
        val numeric = XML_NUMERIC_ENTITY.replace(value) { match ->
            val token = match.groupValues[1]
            val codePoint = if (token.startsWith("x", ignoreCase = true)) {
                token.drop(1).toIntOrNull(16)
            } else {
                token.toIntOrNull()
            }
            codePoint?.takeIf(Character::isValidCodePoint)
                ?.let { String(Character.toChars(it)) }
                ?: match.value
        }
        return numeric
            .replace("&quot;", "\"")
            .replace("&apos;", "'")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&amp;", "&")
    }

    private fun checkAdler32(bytes: ByteArray, expected: Long, reason: String = "校验和不匹配") {
        val adler = Adler32()
        adler.update(bytes)
        if (adler.value != expected) {
            throw MdxParseException("$reason: 计算=${adler.value} 文件=$expected")
        }
    }

    private fun ensureRange(channel: SeekableByteChannel, offset: Long, size: Long) {
        if (offset < 0 || size < 0 || offset > channel.size() - size) throw MdxParseException()
    }

    private class ByteCursor(private val bytes: ByteArray) {
        var position: Int = 0
            private set

        fun hasRemaining(): Boolean = position < bytes.size
        fun remaining(): Int = bytes.size - position

        fun skip(count: Int) {
            if (count < 0 || count > remaining()) throw MdxParseException()
            position += count
        }

        fun readUnsignedByte(): Int {
            if (remaining() < 1) throw MdxParseException()
            return bytes[position++].toInt() and 0xff
        }

        fun readUnsignedShort(): Int {
            if (remaining() < 2) throw MdxParseException()
            val value = ((bytes[position].toInt() and 0xff) shl 8) or
                (bytes[position + 1].toInt() and 0xff)
            position += 2
            return value
        }

        fun readNumber(width: Int): Long {
            if (width !in intArrayOf(4, 8) || remaining() < width) throw MdxParseException()
            val buffer = ByteBuffer.wrap(bytes, position, width).order(ByteOrder.BIG_ENDIAN)
            position += width
            return if (width == 8) buffer.long else buffer.int.toLong() and 0xffffffffL
        }
    }

    private inner class RecordInputStream(
        private val channel: SeekableByteChannel,
        private val blocks: List<RecordBlockInfo>,
        private var globalPosition: Long,
        private var remaining: Long,
    ) : InputStream() {
        private var block: ByteArray? = null
        private var blockIndex = -1
        private var blockPosition = 0
        private var closed = false
        private val singleByte = ByteArray(1)

        override fun read(): Int {
            val count = read(singleByte, 0, 1)
            return if (count < 0) -1 else singleByte[0].toInt() and 0xff
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (closed) throw IOException("Stream closed")
            if (offset < 0 || length < 0 || offset > buffer.size - length) throw IndexOutOfBoundsException()
            if (length == 0) return 0
            if (remaining == 0L) return -1
            val index = findBlock(globalPosition)
            if (index != blockIndex) {
                val info = blocks[index]
                block = readCompressedBlock(
                    channel,
                    info.compressedOffset,
                    info.compressedSize,
                    info.decompressedSize,
                )
                blockIndex = index
            }
            val currentBlock = block ?: throw MdxParseException()
            blockPosition = (globalPosition - blocks[index].decompressedOffset).toInt()
            val count = minOf(length.toLong(), remaining, (currentBlock.size - blockPosition).toLong()).toInt()
            if (count <= 0) throw MdxParseException()
            System.arraycopy(currentBlock, blockPosition, buffer, offset, count)
            globalPosition += count
            remaining -= count
            blockPosition += count
            return count
        }

        override fun skip(count: Long): Long {
            if (closed || count <= 0 || remaining == 0L) return 0
            val skipped = min(count, remaining)
            globalPosition += skipped
            remaining -= skipped
            // 保留当前已解压块：下一段正文常在同一记录块内，跳过不应让它重新解压。
            return skipped
        }

        override fun available(): Int = min(remaining, Int.MAX_VALUE.toLong()).toInt()

        override fun close() {
            closed = true
            block = null
        }

        private fun findBlock(position: Long): Int {
            var low = 0
            var high = blocks.lastIndex
            while (low <= high) {
                val middle = (low + high).ushr(1)
                val info = blocks[middle]
                when {
                    position < info.decompressedOffset -> high = middle - 1
                    position >= info.decompressedOffset + info.decompressedSize -> low = middle + 1
                    else -> return middle
                }
            }
            throw MdxParseException()
        }
    }

    private companion object {
        const val MAX_HEADER_SIZE = 1024 * 1024
        const val MAX_BLOCK_SIZE = 64 * 1024 * 1024

        /** 块类型：zlib 压缩（MDict 2.x 最常见）。 */
        const val BLOCK_TYPE_ZLIB = 0x02000000

        /** 顺序扫描词块时每次读取的字节数。 */
        const val SCAN_CHUNK_SIZE = 64 * 1024

        /** Encrypted 标记：词块索引块被加密。 */
        const val ENCRYPT_KEY_INFO_MASK = 0x02
        val STYLE_REFERENCE = Regex("`(\\d+)`")
        val STYLE_LINE_BREAK = Regex("\\r\\n|\\r|\\n")
        val XML_NUMERIC_ENTITY = Regex("&#([xX][0-9a-fA-F]+|[0-9]+);")
        val HEADER_ATTRIBUTE = Regex(
            "([A-Za-z_][A-Za-z0-9_]*)\\s*=\\s*([\"'])(.*?)\\2",
            RegexOption.DOT_MATCHES_ALL,
        )

        fun isUtf16(charset: Charset): Boolean = charset.name().startsWith("UTF-16")
    }
}

private fun readNumber(channel: SeekableByteChannel, width: Int): Long {
    val bytes = readFully(channel, width)
    val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.BIG_ENDIAN)
    return when (width) {
        4 -> buffer.int.toLong() and 0xffffffffL
        8 -> buffer.long
        else -> throw MdxParseException()
    }
}

private fun readNumber(buffer: ByteBuffer, width: Int): Long = when (width) {
    4 -> buffer.int.toLong() and 0xffffffffL
    8 -> buffer.long
    else -> throw MdxParseException()
}

private fun readUnsignedInt(channel: SeekableByteChannel, order: ByteOrder): Long =
    ByteBuffer.wrap(readFully(channel, 4)).order(order).int.toLong() and 0xffffffffL

private fun readFully(channel: SeekableByteChannel, size: Int): ByteArray {
    if (size < 0) throw MdxParseException()
    val result = ByteArray(size)
    val buffer = ByteBuffer.wrap(result)
    while (buffer.hasRemaining()) {
        val count = channel.read(buffer)
        if (count < 0) throw EOFException("Unexpected end of MDict file")
    }
    return result
}

private fun readFully(input: InputStream, size: Int): ByteArray {
    if (size < 0) throw MdxParseException()
    val result = ByteArray(size)
    var position = 0
    while (position < size) {
        val count = input.read(result, position, size - position)
        if (count < 0) throw MdxParseException()
        position += count
    }
    return result
}

private fun skipFully(input: InputStream, count: Long) {
    var remaining = count
    while (remaining > 0) {
        val skipped = input.skip(remaining)
        if (skipped > 0) {
            remaining -= skipped
        } else if (input.read() < 0) {
            throw MdxParseException()
        } else {
            remaining--
        }
    }
}

private fun checkedInt(value: Long, maximum: Int): Int {
    if (value < 0 || value > maximum) throw MdxParseException()
    return value.toInt()
}

private fun checkedCount(value: Long): Int = checkedInt(value, 1_000_000)

private fun checkedLength(value: Long): Int = checkedInt(value, Int.MAX_VALUE)
