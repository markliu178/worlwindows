package worlwindow.app.audio

import android.content.Context
import android.media.MediaPlayer
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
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
 *
 * 并发安全：MediaPlayer 的 native 对象不能在 prepare/start 期间被另一线程 release，
 * 否则快速连续学习（每张卡自动发音 + 退出释放）会出现 native 崩溃（闪退）。
 * [play] 全程持有 mutex；[release] 用 tryLock 不阻塞 UI，拿不到锁时置标志，
 * 由正在播放的协程在安全点自行停止。
 */
class MddAudioPlayer(context: Context) {

    private val appContext = context.applicationContext
    private val mutex = Mutex()

    @Volatile
    private var releaseRequested = false

    @Volatile
    private var player: MediaPlayer? = null
    private var tempFile: File? = null

    /** 当前及后续音频的播放速度（0.25–3.0，默认 1.0）。 */
    @Volatile
    private var speed: Float = 1f

    /** 当前已开始播放的音频完成信号；无播放时为 null。 */
    @Volatile
    private var activePlayback: CompletableDeferred<Unit>? = null

    /**
     * 等待当前已经开始的播放自然结束（用于切到新卡片时不打断已开始的发音，
     * 新卡发音等旧发音播完再开始）。没有播放时立即返回。
     */
    suspend fun awaitIdle() {
        activePlayback?.await()
    }

    /**
     * 播放一段音频流，返回时长毫秒；打不开/解码失败返回 0（静音，不提示）。
     * 开始播放前会打断上一次未完成的播放（快速学习高频推进场景）。
     */
    suspend fun play(input: InputStream): Long = mutex.withLock {
        if (releaseRequested) {
            // 上次 release 发生在本次播放准备期间：安全点停止旧播放，本次正常继续。
            releaseRequested = false
            stopLocked()
        }
        stopLocked()

        val file = withContext(Dispatchers.IO) {
            try {
                copyToTempFile(input)
            } catch (error: kotlinx.coroutines.CancellationException) {
                throw error
            } catch (error: Exception) {
                null
            }
        } ?: return 0L

        val mp = MediaPlayer()
        val duration = try {
            withContext(Dispatchers.IO) {
                mp.setDataSource(file.absolutePath)
                mp.prepare()
            }
            // prepare 完成后再检查一次取消：切卡时尚未开始播放的旧发音必须取消，不启动。
            currentCoroutineContext().ensureActive()
            player = mp
            tempFile = file
            applySpeedLocked()
            val durationMs = mp.duration.coerceAtLeast(0).toLong()
            activePlayback = CompletableDeferred()
            mp.setOnCompletionListener { finished -> onCompletion(finished, file) }
            mp.start()
            if (releaseRequested) {
                releaseRequested = false
                stopLocked()
                return 0L
            }
            durationMs
        } catch (error: kotlinx.coroutines.CancellationException) {
            // 取消（超时/退出等）发生在 prepare 期间：尚未挂到 player 上，需在此释放 native 资源。
            if (player === mp) {
                stopLocked()
            } else {
                runCatching { mp.release() }
                runCatching { file.delete() }
            }
            throw error
        } catch (error: Exception) {
            stopLocked()
            runCatching { mp.release() }
            runCatching { file.delete() }
            0L
        }
        duration
    }

    /** 暂停当前播放（例句学习）；没有播放或拿不到锁时忽略。 */
    fun pause() = withPlayerLock { mp -> if (mp.isPlaying) mp.pause() }

    /** 继续当前播放；已经播完或没有播放时忽略。 */
    fun resume() = withPlayerLock { mp -> if (!mp.isPlaying) mp.start() }

    /** 设置播放速度并立即应用到当前音频。 */
    fun setSpeed(value: Float) {
        speed = value.coerceIn(MIN_SPEED, MAX_SPEED)
        withPlayerLock { applySpeedLocked() }
    }

    /** 停止当前播放但保留播放器实例，供下次播放使用。 */
    fun stop() {
        if (!mutex.tryLock()) return
        try {
            stopLocked()
        } finally {
            mutex.unlock()
        }
    }

    private inline fun withPlayerLock(crossinline block: (MediaPlayer) -> Unit) {
        val mp = player ?: return
        if (!mutex.tryLock()) return
        try {
            runCatching { block(mp) }
        } finally {
            mutex.unlock()
        }
    }

    private fun applySpeedLocked() {
        val mp = player ?: return
        runCatching { mp.playbackParams = mp.playbackParams.setSpeed(speed) }
    }

    /** 立即停止并释放当前播放（退出学习、ViewModel 清理时调用）。 */
    fun release() {
        releaseRequested = true
        if (mutex.tryLock()) {
            try {
                releaseRequested = false
                stopLocked()
            } finally {
                mutex.unlock()
            }
        }
        // 拿不到锁说明正在 prepare/start；标志由 play 的安全点处理，避免 native 层并发崩溃。
    }

    /** 播放完成回调也在锁内处理，避免与 release / 下一次 play 的 native 操作交错。 */
    private fun onCompletion(finished: MediaPlayer, file: File) {
        if (!mutex.tryLock()) return
        try {
            if (player !== finished) return
            player = null
            runCatching { finished.release() }
            if (tempFile === file) {
                tempFile = null
                runCatching { file.delete() }
            }
            finishActiveLocked()
        } finally {
            mutex.unlock()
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
        finishActiveLocked()
    }

    private fun finishActiveLocked() {
        val playback = activePlayback
        activePlayback = null
        playback?.complete(Unit)
    }

    private fun copyToTempFile(input: InputStream): File {
        val dir = File(appContext.cacheDir, AUDIO_CACHE_DIR)
        if (!dir.exists()) dir.mkdirs()
        val file = File(dir, "audio_${System.nanoTime()}.tmp")
        try {
            input.use { source ->
                file.outputStream().use { output ->
                    source.copyTo(output)
                }
            }
            return file
        } catch (error: Throwable) {
            runCatching { file.delete() }
            throw error
        }
    }

    private companion object {
        const val AUDIO_CACHE_DIR = "audio_cache"

        /** MediaPlayer 支持的常用倍速范围。 */
        const val MIN_SPEED = 0.25f
        const val MAX_SPEED = 3.0f
    }
}
