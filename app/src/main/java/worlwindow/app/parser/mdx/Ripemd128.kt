package worlwindow.app.parser.mdx

/**
 * RIPEMD-128（纯 JVM 实现）。
 *
 * 用于解密 MDict 词块索引（Encrypted 标记含 0x02 时）：
 * `key = RIPEMD128(block[4..8] + 95 36 00 00)`，见 mdict-analysis 的 ripemd128.py
 * 与词悦 dict_reader 的 mdx_crypto.dart。
 */
internal object Ripemd128 {

    /** 计算 128 位摘要（16 字节，小端字序，与 MDict 使用的实现一致）。 */
    fun hash(message: ByteArray): ByteArray {
        var h0 = 0x67452301
        var h1 = -0x10325477 // 0xefcdab89
        var h2 = -0x67452302 // 0x98badcfe
        var h3 = 0x10325476

        val padded = pad(message)
        var block = 0
        while (block < padded.size) {
            val x = IntArray(16) { index -> readIntLittleEndian(padded, block + index * 4) }
            var a = h0
            var b = h1
            var c = h2
            var d = h3
            var ap = h0
            var bp = h1
            var cp = h2
            var dp = h3

            for (j in 0 until 64) {
                var t = Integer.rotateLeft(a + f(j, b, c, d) + x[R[j]] + K[j ushr 4], S[j])
                a = d
                d = c
                c = b
                b = t

                t = Integer.rotateLeft(
                    ap + f(63 - j, bp, cp, dp) + x[RP[j]] + KP[j ushr 4],
                    SP[j],
                )
                ap = dp
                dp = cp
                cp = bp
                bp = t
            }

            val t = h1 + c + dp
            h1 = h2 + d + ap
            h2 = h3 + a + bp
            h3 = h0 + b + cp
            h0 = t
            block += 64
        }

        val result = ByteArray(16)
        writeIntLittleEndian(result, 0, h0)
        writeIntLittleEndian(result, 4, h1)
        writeIntLittleEndian(result, 8, h2)
        writeIntLittleEndian(result, 12, h3)
        return result
    }

    private fun f(j: Int, x: Int, y: Int, z: Int): Int = when {
        j < 16 -> x xor y xor z
        j < 32 -> (x and y) or (z and x.inv())
        j < 48 -> (x or y.inv()) xor z
        else -> (x and z) or (y and z.inv())
    }

    /** 补 0x80、补零到 56 (mod 64)，再追加 64 位小端消息位长。 */
    private fun pad(message: ByteArray): ByteArray {
        val originalBits = message.size.toLong() * 8
        // 与 Python 的 (origlen - 56) % 64 一致：Kotlin 的 % 对负数返回负余数，必须用 floorMod。
        val padLength = 64 - Math.floorMod(message.size - 56, 64)
        val result = ByteArray(message.size + padLength + 8)
        message.copyInto(result)
        result[message.size] = 0x80.toByte()
        for (index in 0 until 8) {
            result[result.size - 8 + index] = ((originalBits ushr (8 * index)) and 0xff).toByte()
        }
        return result
    }

    private fun readIntLittleEndian(bytes: ByteArray, position: Int): Int =
        (bytes[position].toInt() and 0xff) or
            ((bytes[position + 1].toInt() and 0xff) shl 8) or
            ((bytes[position + 2].toInt() and 0xff) shl 16) or
            ((bytes[position + 3].toInt() and 0xff) shl 24)

    private fun writeIntLittleEndian(bytes: ByteArray, position: Int, value: Int) {
        bytes[position] = value.toByte()
        bytes[position + 1] = (value ushr 8).toByte()
        bytes[position + 2] = (value ushr 16).toByte()
        bytes[position + 3] = (value ushr 24).toByte()
    }

    /** 消息字选择顺序（左、右两路）。 */
    private val R = intArrayOf(
        0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15,
        7, 4, 13, 1, 10, 6, 15, 3, 12, 0, 9, 5, 2, 14, 11, 8,
        3, 10, 14, 4, 9, 15, 8, 1, 2, 7, 0, 6, 13, 11, 5, 12,
        1, 9, 11, 10, 0, 8, 12, 4, 13, 3, 7, 15, 14, 5, 6, 2,
    )
    private val RP = intArrayOf(
        5, 14, 7, 0, 9, 2, 11, 4, 13, 6, 15, 8, 1, 10, 3, 12,
        6, 11, 3, 7, 0, 13, 5, 10, 14, 15, 8, 12, 4, 9, 1, 2,
        15, 5, 1, 3, 7, 14, 6, 9, 11, 8, 12, 2, 10, 0, 4, 13,
        8, 6, 4, 1, 3, 11, 15, 0, 5, 12, 2, 13, 9, 7, 10, 14,
    )
    private val S = intArrayOf(
        11, 14, 15, 12, 5, 8, 7, 9, 11, 13, 14, 15, 6, 7, 9, 8,
        7, 6, 8, 13, 11, 9, 7, 15, 7, 12, 15, 9, 11, 7, 13, 12,
        11, 13, 6, 7, 14, 9, 13, 15, 14, 8, 13, 6, 5, 12, 7, 5,
        11, 12, 14, 15, 14, 15, 9, 8, 9, 14, 5, 6, 8, 6, 5, 12,
    )
    private val SP = intArrayOf(
        8, 9, 9, 11, 13, 15, 15, 5, 7, 7, 8, 11, 14, 14, 12, 6,
        9, 13, 15, 7, 12, 8, 9, 11, 7, 7, 12, 7, 6, 15, 13, 11,
        9, 7, 15, 11, 8, 6, 6, 14, 12, 13, 5, 14, 13, 13, 7, 5,
        15, 5, 8, 11, 14, 14, 6, 14, 6, 9, 12, 9, 12, 5, 15, 8,
    )
    private val K = intArrayOf(
        0x00000000, 0x5a827999, 0x6ed9eba1, 0x8f1bbcdc.toInt(),
    )
    private val KP = intArrayOf(
        0x50a28be6.toInt(), 0x5c4dd124.toInt(), 0x6d703ef3.toInt(), 0x00000000,
    )
}
