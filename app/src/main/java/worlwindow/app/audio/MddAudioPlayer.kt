package worlwindow.app.audio

import android.content.Context
import android.media.MediaPlayer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.InputStream

/**
 * MDD 音频播放器（第 9 层，需求 十）。
 *
 * MediaPlayer 无法直接播放 InputStream，先把 MDD 中的音频资源复制到
 * 缓存目录临时文件再播放；播放完成或被下一次播放打断时释放并删除临时文件，
 * 避免泄漏（需求 9 层实现要点 8：播放器需正确释放）。
 *
 * 所有方法只在 [play] 的调用方协程内阻塞到“准备完成并开始播放”为止，
 * 返回值是音频时长（毫秒），供快速学习推进计时使用（需求 八.5）。
 */
class MddAudioPlayer(context: Context) {

    private val appContext = context.applicationContext
    private val mutex = Mutex()

    private var player: MediaPlayer? = null
    private var tempFile: File? = null

    /**
     * 播放一段音频流，返回时长毫秒；打不开/解码失败返回 0（静音，不提示）。
     * 开始播放前会打断上一次未完成的播放（快速学习高频推进场景）。
     */
    suspend fun play(input: InputStream): Long = mutex.withLock {
        stopLocked()
        val file = withContext(Dispatchers.IO) {
            runCatching { copyToTempFile(input) }.getOrNull()
        } ?: return 0L

        val duration = try {
            val mp = MediaPlayer()
            withContext(Dispatchers.IO) {
                mp.setDataSource(file.absolutePath)
                mp.prepare()
            }
            player = mp
            tempFile = file
            val durationMs = mp.duration.coerceAtLeast(0).toLong()
            mp.setOnCompletionListener { finished ->
                runCatching {
                    finished.stop()
                    finished.release()
                }
                if (player === finished) {
                    player = null
                }
                if (tempFile === file) {
                    tempFile = null
                }
                runCatching { file.delete() }
            }
            mp.start()
            durationMs
        } catch (error: Exception) {
            if (error is kotlinx.coroutines.CancellationException) throw error
            stopLocked()
            runCatching { file.delete() }
            0L
        }
        duration
    }

    /** 立即停止并释放当前播放（退出学习、ViewModel 清理时调用）。 */
    fun release() {
        // play() 内部持有锁，这里用非阻塞尝试避免卡 UI；失败说明正有播放在准备中，
        // 由 play 的 stopLocked 兜底释放。
        val current = player
        if (current != null) {
            runCatching {
                current.stop()
                current.release()
            }
            player = null
        }
        tempFile?.let { file ->
            tempFile = null
            runCatching { file.delete() }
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
        tempFile?.let { file ->
            tempFile = null
            runCatching { file.delete() }
        }
    }

    private fun copyToTempFile(input: InputStream): File {
        val dir = File(appContext.cacheDir, AUDIO_CACHE_DIR)
        if (!dir.exists()) dir.mkdirs()
        val file = File(dir, "audio_${System.nanoTime()}.tmp")
        input.use { source ->
            file.outputStream().use { output ->
                source.copyTo(output)
            }
        }
        return file
    }

    private companion object {
        const val AUDIO_CACHE_DIR = "audio_cache"
    }
}
