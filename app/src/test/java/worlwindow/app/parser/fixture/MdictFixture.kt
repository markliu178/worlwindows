package worlwindow.app.parser.fixture

import org.anarres.lzo.LzoAlgorithm
import org.anarres.lzo.LzoLibrary
import org.anarres.lzo.lzo_uintp
import worlwindow.app.parser.mdx.Ripemd128
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import java.nio.charset.Charset
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.StandardOpenOption
import java.util.zip.Adler32
import java.util.zip.Deflater

/** 按 GoldenDict MdictParser 的布局生成小型标准二进制测试词典。 */
object MdictFixture {

    fun createMdx(
        entries: List<Pair<String, String>>,
        version: Double = 2.0,
        charset: Charset = StandardCharsets.UTF_16LE,
        compression: Int = 2,
        entriesPerKeyBlock: Int = entries.size.coerceAtLeast(1),
        recordChunkSize: Int = Int.MAX_VALUE,
        encrypted: Int = 0,
        styleSheet: String? = null,
        corruptKeyInfo: Boolean = false,
        encryptKeyInfo: Boolean = false,
    ): ByteArray = create(
        keys = entries.map { it.first },
        records = entries.map { (_, article) -> article.toByteArray(charset) + terminator(charset) },
        version = version,
        charset = charset,
        compression = compression,
        entriesPerKeyBlock = entriesPerKeyBlock,
        recordChunkSize = recordChunkSize,
        encrypted = encrypted,
        styleSheet = styleSheet,
        corruptKeyInfo = corruptKeyInfo,
        encryptKeyInfo = encryptKeyInfo,
        title = "GoldenDict layout fixture",
    )

    fun createMdd(
        resources: List<Pair<String, ByteArray>>,
        version: Double = 2.0,
        charset: Charset = StandardCharsets.UTF_16LE,
        compression: Int = 2,
        entriesPerKeyBlock: Int = resources.size.coerceAtLeast(1),
        recordChunkSize: Int = Int.MAX_VALUE,
    ): ByteArray = create(
        keys = resources.map { it.first },
        records = resources.map { it.second },
        version = version,
        charset = charset,
        compression = compression,
        entriesPerKeyBlock = entriesPerKeyBlock,
        recordChunkSize = recordChunkSize,
        encrypted = 0,
        styleSheet = null,
        corruptKeyInfo = false,
        encryptKeyInfo = false,
        title = "MDD fixture",
    )

    fun <T> withChannel(bytes: ByteArray, block: (FileChannel) -> T): T {
        val path = Files.createTempFile("mdict-fixture", ".bin")
        return try {
            Files.write(path, bytes)
            FileChannel.open(path, StandardOpenOption.READ).use(block)
        } finally {
            Files.deleteIfExists(path)
        }
    }

    private fun create(
        keys: List<String>,
        records: List<ByteArray>,
        version: Double,
        charset: Charset,
        compression: Int,
        entriesPerKeyBlock: Int,
        recordChunkSize: Int,
        encrypted: Int,
        styleSheet: String?,
        corruptKeyInfo: Boolean,
        encryptKeyInfo: Boolean,
        title: String,
    ): ByteArray {
        require(keys.size == records.size)
        val numberWidth = if (version >= 2.0) 8 else 4
        val keyGroups = keys.indices.chunked(entriesPerKeyBlock)
        val recordOffsets = LongArray(keys.size)
        val allRecords = ByteArrayOutputStream()
        records.forEachIndexed { index, record ->
            recordOffsets[index] = allRecords.size().toLong()
            allRecords.write(record)
        }
        val recordBytes = allRecords.toByteArray()

        val encodedKeyBlocks = keyGroups.map { indices ->
            val uncompressed = bytes {
                indices.forEach { index ->
                    writeNumber(recordOffsets[index], numberWidth)
                    write(keys[index].toByteArray(charset))
                    write(terminator(charset))
                }
            }
            compressBlock(uncompressed, compression)
        }
        val keyInfo = bytes {
            keyGroups.forEachIndexed { blockIndex, indices ->
                val uncompressedSize = keysSize(indices, keys, numberWidth, charset)
                writeNumber(indices.size.toLong(), numberWidth)
                listOf(keys[indices.first()], keys[indices.last()]).forEach { key ->
                    val encoded = key.toByteArray(charset)
                    val size = if (isUtf16(charset)) key.length else encoded.size
                    if (version >= 2.0) writeShort(size) else writeByte(size)
                    write(encoded)
                    if (version >= 2.0) write(terminator(charset))
                }
                writeNumber(encodedKeyBlocks[blockIndex].size.toLong(), numberWidth)
                writeNumber(uncompressedSize, numberWidth)
            }
        }
        val encodedKeyInfoPlain = if (version >= 2.0) compressBlock(keyInfo, compression) else keyInfo
        // 模拟 Encrypted 含 0x02 的词典：词块索引负载按 MDict 固定算法加密，块头（类型/校验和）不变。
        val encodedKeyInfoEncrypted = if (encryptKeyInfo) {
            encryptKeyBlockInfoPayload(encodedKeyInfoPlain)
        } else {
            encodedKeyInfoPlain
        }
        // 模拟“词块索引被加密/损坏、词块本身可读”的词典：破坏 zlib 负载，块头保持完整。
        val encodedKeyInfo = if (corruptKeyInfo) {
            encodedKeyInfoEncrypted.copyOf().also { bytes ->
                if (bytes.size > 9) bytes[9] = (bytes[9].toInt() xor 0x5a).toByte()
            }
        } else {
            encodedKeyInfoEncrypted
        }

        val recordChunks = if (recordBytes.isEmpty()) {
            emptyList()
        } else {
            recordBytes.asList().chunked(recordChunkSize).map { chunk -> chunk.toByteArray() }
        }
        val encodedRecordBlocks = recordChunks.map { compressBlock(it, compression) }
        val keyHeader = bytes {
            writeNumber(keyGroups.size.toLong(), numberWidth)
            writeNumber(keys.size.toLong(), numberWidth)
            if (version >= 2.0) writeNumber(keyInfo.size.toLong(), numberWidth)
            writeNumber(encodedKeyInfo.size.toLong(), numberWidth)
            writeNumber(encodedKeyBlocks.sumOf { it.size }.toLong(), numberWidth)
        }

        return bytes {
            val styleSheetAttribute = styleSheet?.let { style ->
                val escaped = style.replace("&", "&amp;")
                    .replace("<", "&lt;")
                    .replace(">", "&gt;")
                    .replace("\"", "&quot;")
                " StyleSheet=\"$escaped\""
            }.orEmpty()
            val header = """
                <Dictionary GeneratedByEngineVersion="$version" RequiredEngineVersion="$version" Encrypted="$encrypted" Encoding="${charset.name()}" Title="$title" Description="Fixture description"$styleSheetAttribute/>
            """.trimIndent().toByteArray(StandardCharsets.UTF_16LE) + byteArrayOf(0, 0)
            writeInt(header.size)
            write(header)
            writeIntLittleEndian(adler(header))
            write(keyHeader)
            if (version >= 2.0) writeInt(adler(keyHeader))
            write(encodedKeyInfo)
            encodedKeyBlocks.forEach(::write)

            writeNumber(encodedRecordBlocks.size.toLong(), numberWidth)
            writeNumber(keys.size.toLong(), numberWidth)
            writeNumber((encodedRecordBlocks.size * numberWidth * 2).toLong(), numberWidth)
            writeNumber(encodedRecordBlocks.sumOf { it.size }.toLong(), numberWidth)
            encodedRecordBlocks.zip(recordChunks).forEach { (compressed, original) ->
                writeNumber(compressed.size.toLong(), numberWidth)
                writeNumber(original.size.toLong(), numberWidth)
            }
            encodedRecordBlocks.forEach(::write)
        }
    }

    private fun keysSize(
        indices: List<Int>,
        keys: List<String>,
        numberWidth: Int,
        charset: Charset,
    ): Long = indices.sumOf { index ->
        numberWidth + keys[index].toByteArray(charset).size + terminator(charset).size
    }.toLong()

    private fun compressBlock(data: ByteArray, compression: Int): ByteArray {
        val payload = when (compression) {
            0 -> data
            1 -> {
                val compressor = LzoLibrary.getInstance().newCompressor(LzoAlgorithm.LZO1X, null)
                val output = ByteArray(data.size + data.size / 16 + 64 + 3)
                val outputLength = lzo_uintp()
                compressor.compress(data, 0, data.size, output, 0, outputLength)
                output.copyOf(outputLength.value)
            }
            2 -> {
                val deflater = Deflater()
                deflater.setInput(data)
                deflater.finish()
                val output = ByteArrayOutputStream()
                val buffer = ByteArray(4096)
                while (!deflater.finished()) {
                    val count = deflater.deflate(buffer)
                    output.write(buffer, 0, count)
                }
                deflater.end()
                output.toByteArray()
            }
            else -> error("Unsupported fixture compression")
        }
        return bytes {
            writeInt(
                when (compression) {
                    0 -> 0x00000000
                    1 -> 0x01000000
                    2 -> 0x02000000
                    else -> 0
                },
            )
            writeInt(adler(data))
            write(payload)
        }
    }

    /** 与 MdxReader 的解密互逆：按 MDict 固定算法加密词块索引负载，保留 8 字节块头。 */
    private fun encryptKeyBlockInfoPayload(block: ByteArray): ByteArray {
        val key = Ripemd128.hash(block.copyOfRange(4, 8) + byteArrayOf(0x95.toByte(), 0x36, 0, 0))
        val result = block.copyOf()
        var previousCipher = 0x36
        for (index in 0 until result.size - 8) {
            val position = index + 8
            val plain = result[position].toInt() and 0xff
            var cipher = plain xor previousCipher xor (index and 0xff) xor
                (key[index % key.size].toInt() and 0xff)
            cipher = ((cipher shr 4) or (cipher shl 4)) and 0xff
            previousCipher = cipher
            result[position] = cipher.toByte()
        }
        return result
    }

    private fun terminator(charset: Charset): ByteArray =
        if (isUtf16(charset)) byteArrayOf(0, 0) else byteArrayOf(0)

    private fun isUtf16(charset: Charset): Boolean = charset.name().startsWith("UTF-16")

    private fun adler(data: ByteArray): Int {
        val checksum = Adler32()
        checksum.update(data)
        return checksum.value.toInt()
    }

    private fun bytes(block: ByteArrayOutputStream.() -> Unit): ByteArray =
        ByteArrayOutputStream().apply(block).toByteArray()

    private fun ByteArrayOutputStream.writeNumber(value: Long, width: Int) {
        if (width == 8) {
            write(ByteBuffer.allocate(8).order(ByteOrder.BIG_ENDIAN).putLong(value).array())
        } else {
            writeInt(value.toInt())
        }
    }

    private fun ByteArrayOutputStream.writeByte(value: Int) {
        write(value and 0xff)
    }

    private fun ByteArrayOutputStream.writeShort(value: Int) {
        write((value ushr 8) and 0xff)
        write(value and 0xff)
    }

    private fun ByteArrayOutputStream.writeInt(value: Int) {
        write(ByteBuffer.allocate(4).order(ByteOrder.BIG_ENDIAN).putInt(value).array())
    }

    private fun ByteArrayOutputStream.writeIntLittleEndian(value: Int) {
        write(byteArrayOf(value.toByte(), (value ushr 8).toByte(), (value ushr 16).toByte(), (value ushr 24).toByte()))
    }
}
