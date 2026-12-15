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

/** 可识别的 MDict 解析失败，导入层统一显示“解析失败”。 */
class MdxParseException(cause: Throwable? = null) : IOException("解析失败", cause)

internal data class MdxStyleSheet(val prefix: String, val suffix: String)

internal data class KeyBlockInfo(
    val compressedOffset: Long,
    val compressedSize: Int,
    val decompressedSize: Int,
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

    /** 批量正文读取：只解析一次文件头，每条只解压其所在的记录块。 */
    internal fun readArticles(
        channel: SeekableByteChannel,
        structure: MdxStructure,
        locations: List<MdxKeyLocation>,
    ): List<String> = locations.map { location ->
        readArticle(channel, structure, location.offset, location.length)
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
                ?: throw MdxParseException()
            if (version <= 0.0) throw MdxParseException()
            if ((attributes["Encrypted"]?.toIntOrNull() ?: 0) != 0) throw MdxParseException()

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
                checkAdler32(keyHeader, readUnsignedInt(channel, ByteOrder.BIG_ENDIAN))
            }
            if (entryCount < 0 || entryCount > Int.MAX_VALUE || keyBlocksSize < 0) {
                throw MdxParseException()
            }

            val keyInfoOffset = channel.position()
            val compressedKeyInfo = readFully(channel, keyInfoSize)
            val keyInfo = if (version >= 2.0) {
                decompressBlock(compressedKeyInfo, keyInfoDecompressedSize)
            } else {
                compressedKeyInfo
            }
            val keyBlocksOffset = keyInfoOffset + keyInfoSize
            val keyBlocks = parseKeyBlockInfo(
                bytes = keyInfo,
                count = keyBlockCount,
                numberWidth = numberWidth,
                encoding = encoding,
                version = version,
                blocksOffset = keyBlocksOffset,
            )
            if (keyBlocks.sumOf { it.compressedSize.toLong() } != keyBlocksSize) {
                throw MdxParseException()
            }

            val recordHeaderOffset = keyBlocksOffset + keyBlocksSize
            ensureRange(channel, recordHeaderOffset, numberWidth * 4L)
            channel.position(recordHeaderOffset)
            val recordBlockCount = checkedCount(readNumber(channel, numberWidth))
            readNumber(channel, numberWidth) // 词条总数，与词条块头重复。
            val recordInfoSize = readNumber(channel, numberWidth)
            val recordBlocksSize = readNumber(channel, numberWidth)
            if (recordInfoSize != recordBlockCount.toLong() * numberWidth * 2L || recordBlocksSize < 0) {
                throw MdxParseException()
            }
            val recordsOffset = recordHeaderOffset + numberWidth * 4L + recordInfoSize
            ensureRange(channel, recordsOffset, recordBlocksSize)

            val recordBlocks = ArrayList<RecordBlockInfo>(recordBlockCount)
            var compressedOffset = recordsOffset
            var decompressedOffset = 0L
            repeat(recordBlockCount) {
                val compressedSize = checkedInt(readNumber(channel, numberWidth), MAX_BLOCK_SIZE)
                val decompressedSize = checkedInt(readNumber(channel, numberWidth), MAX_BLOCK_SIZE)
                if (compressedSize <= 8 || decompressedSize < 0) throw MdxParseException()
                recordBlocks += RecordBlockInfo(
                    compressedOffset = compressedOffset,
                    compressedSize = compressedSize,
                    decompressedOffset = decompressedOffset,
                    decompressedSize = decompressedSize,
                )
                compressedOffset += compressedSize
                decompressedOffset += decompressedSize
            }
            if (compressedOffset - recordsOffset != recordBlocksSize) throw MdxParseException()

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
            )
        } catch (error: MdxParseException) {
            throw error
        } catch (error: Exception) {
            throw MdxParseException(error)
        }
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
            repeat(2) {
                val textSize = if (isVersion2) cursor.readUnsignedShort() else cursor.readUnsignedByte()
                val terminatorSize = if (isVersion2) 1 else 0
                val byteSize = if (isUtf16) (textSize + terminatorSize) * 2 else textSize + terminatorSize
                cursor.skip(byteSize)
            }
            val compressedSize = checkedInt(cursor.readNumber(numberWidth), MAX_BLOCK_SIZE)
            val decompressedSize = checkedInt(cursor.readNumber(numberWidth), MAX_BLOCK_SIZE)
            if (compressedSize <= 8 || decompressedSize < 0) throw MdxParseException()
            blocks += KeyBlockInfo(
                compressedOffset = compressedOffset,
                compressedSize = compressedSize,
                decompressedSize = decompressedSize,
            )
            compressedOffset += compressedSize
        }
        if (blocks.size != count) throw MdxParseException()
        return blocks
    }

    private fun parseKeyBlock(bytes: ByteArray, structure: MdxStructure): List<MdxKeyRecord> {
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
            throw MdxParseException(error)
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
            throw MdxParseException(error)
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

    private fun checkAdler32(bytes: ByteArray, expected: Long) {
        val adler = Adler32()
        adler.update(bytes)
        if (adler.value != expected) throw MdxParseException()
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
            blockIndex = -1
            block = null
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
