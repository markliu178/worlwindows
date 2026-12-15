package worlwindow.app.audio

import android.content.Context
import android.content.res.AssetFileDescriptor
import android.media.MediaPlayer
import android.net.Uri
import androidx.annotation.RawRes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * 滑动音效播放器（第 9 层，需求 五.8、十.8）。
 *
 * - 内置音效：res/raw 资源（软件自带，可随 GPL-3.0 分发）；
 * - 自定义音效：SAF 持久化 URI（mp3/ogg/wav）；
 * - 返回音效时长（毫秒），供快速学习推进计时（需求 八.5）；
 * - 无声/失败返回 0，不提示。
 */
class SoundEffectPlayer(context: Context) {

    private val appContext = context.applicationContext
    private val mutex = Mutex()
    private var player: MediaPlayer? = null

    /** 播放内置音效资源。 */
    suspend fun playRaw(@RawRes resId: Int): Long = mutex.withLock {
        stopLocked()
        playWith { openRawDescriptor(resId) }
    }

    /** 播放 SAF 选择的自定义音效（持久化 URI）。 */
    suspend fun playUri(uri: Uri): Long = mutex.withLock {
        stopLocked()
        playWith { openContentDescriptor(uri) }
    }

    /** 立即停止并释放当前播放。 */
    fun release() {
        player?.let { mp ->
            runCatching {
                mp.stop()
                mp.release()
            }
        }
        player = null
    }

    // ------------------------------------------------------------------ 内部

    /**
     * 通用播放：描述符打开与准备在 IO 线程完成后读取时长并开始播放；
     * 完成回调中释放。返回时长毫秒；失败返回 0（静音，不提示）。
     */
    private suspend fun playWith(openDescriptor: suspend () -> MediaPlayer): Long = try {
        val mp = withContext(Dispatchers.IO) { openDescriptor() }
        withContext(Dispatchers.IO) { mp.prepare() }
        player = mp
        val durationMs = mp.duration.coerceAtLeast(0).toLong()
        mp.setOnCompletionListener { finished ->
            runCatching {
                finished.stop()
                finished.release()
            }
            if (player === finished) {
                player = null
            }
        }
        mp.start()
        durationMs
    } catch (error: Exception) {
        if (error is kotlinx.coroutines.CancellationException) throw error
        stopLocked()
        0L
    }

    private fun openRawDescriptor(resId: Int): MediaPlayer {
        val afd: AssetFileDescriptor = appContext.resources.openRawResourceFd(resId)
        return MediaPlayer().also { mp ->
            try {
                mp.setDataSource(afd.fileDescriptor, afd.startOffset, afd.length)
                afd.close()
            } catch (error: Exception) {
                runCatching { afd.close() }
                throw error
            }
        }
    }

    private fun openContentDescriptor(uri: Uri): MediaPlayer {
        val afd: AssetFileDescriptor = appContext.contentResolver
            .openAssetFileDescriptor(uri, "r")
            ?: throw IllegalStateException("无法打开音效文件")
        return MediaPlayer().also { mp ->
            try {
                mp.setDataSource(afd.fileDescriptor, afd.startOffset, afd.length)
                afd.close()
            } catch (error: Exception) {
                runCatching { afd.close() }
                throw error
            }
        }
    }

    private fun stopLocked() {
        player?.let { mp ->
            runCatching {
                mp.stop()
                mp.release()
            }
        }
        player = null
    }
}
