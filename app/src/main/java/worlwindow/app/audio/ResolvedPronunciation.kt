package worlwindow.app.audio

import java.io.Closeable
import java.io.InputStream

/**
 * 已解析但尚未播放的发音音频流。
 *
 * 用于“先解析、后播放”：自动发音可在等待滑动音效/上一段发音时提前定位资源，
 * 真正轮到播放时再交给播放器；若切卡取消且未播放，由调用方 [close] 释放。
 */
class ResolvedPronunciation internal constructor(
    val source: String,
    val name: String,
    internal val stream: InputStream,
) : Closeable {
    @Volatile
    private var closed = false

    override fun close() {
        if (closed) return
        closed = true
        runCatching { stream.close() }
    }
}
