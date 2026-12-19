package worlwindow.app.audio

import android.content.Context
import android.content.res.AssetFileDescriptor
import android.media.AudioAttributes
import android.media.MediaMetadataRetriever
import android.media.SoundPool
import android.net.Uri
import androidx.annotation.RawRes
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * 滑动音效播放器（第 9 层，需求 五.8、十.8）。
 *
 * 用 SoundPool 预解码后播放：相比每次滑动新建一个 MediaPlayer，不再有每次播放的
 * 解码器与原生缓冲区分配，延迟更低、内存更平稳（快速学习频繁推进时尤其明显）。
 *
 * - 内置音效：res/raw 资源（软件自带，可随 GPL-3.0 分发）；
 * - 自定义音效：SAF 持久化 URI（mp3/ogg/wav）；
 * - 同一时刻只保留一个已加载音效，切换音效时卸载旧的；
 * - 允许多路流同时播放：连续快速滑动时新音效不会掐断上一段（那听起来像“卡顿”）；
 * - 支持 [preloadRaw]/[preloadUri] 预热，进入学习页后首次滑动不再等解码；
 * - 返回音效时长（毫秒），供快速学习推进计时（需求 八.5）；无声/失败返回 0，不提示。
 */
class SoundEffectPlayer(context: Context) {

    private val appContext = context.applicationContext

    /** 在主线程创建：加载完成回调派发到创建线程的 Looper。 */
    private val soundPool: SoundPool = SoundPool.Builder()
        .setMaxStreams(MAX_STREAMS)
        .setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build(),
        )
        .build()

    private val mutex = Mutex()
    private var loaded: LoadedSound? = null

    /** 加载代数：取消后旧文件的完成回调不得干扰新的加载监听。 */
    @Volatile
    private var loadGeneration = 0

    /** 播放内置音效资源。 */
    suspend fun playRaw(@RawRes resId: Int): Long =
        play("raw:$resId") { appContext.resources.openRawResourceFd(resId) }

    /** 播放 SAF 选择的自定义音效（持久化 URI）。 */
    suspend fun playUri(uri: Uri): Long =
        play("uri:$uri") { appContext.contentResolver.openAssetFileDescriptor(uri, "r") }

    /** 预热内置音效：进入学习页时调用，首次滑动立即发声。 */
    suspend fun preloadRaw(@RawRes resId: Int) {
        preload("raw:$resId") { appContext.resources.openRawResourceFd(resId) }
    }

    /** 预热自定义音效（SAF 持久化 URI）。 */
    suspend fun preloadUri(uri: Uri) {
        preload("uri:$uri") { appContext.contentResolver.openAssetFileDescriptor(uri, "r") }
    }

    /** 停止并卸载当前音效（退出学习时调用）；播放器本身可继续使用。 */
    fun release() {
        runCatching { soundPool.autoPause() }
        loaded?.let { runCatching { soundPool.unload(it.soundId) } }
        loaded = null
    }

    // ------------------------------------------------------------------ 内部

    /** 同一音效只加载一次；加载或时长读取失败均按静音处理，不影响调用方流程。 */
    private suspend fun play(
        key: String,
        openDescriptor: () -> AssetFileDescriptor?,
    ): Long = mutex.withLock {
        try {
            val sound = ensureLoaded(key, openDescriptor)
            soundPool.play(sound.soundId, 1f, 1f, 1, 0, 1f)
            sound.durationMs
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            loaded = null
            0L
        }
    }

    /** 预热：失败静默，正式播放时会重试。 */
    private suspend fun preload(
        key: String,
        openDescriptor: () -> AssetFileDescriptor?,
    ) {
        mutex.withLock {
            try {
                withTimeoutOrNull(PRELOAD_TIMEOUT_MS) { ensureLoaded(key, openDescriptor) }
                    ?: run { loaded = null }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                loaded = null
            }
        }
    }

    /** 取已加载音效，必要时解码加载（调用方持有 mutex）。 */
    private suspend fun ensureLoaded(
        key: String,
        openDescriptor: () -> AssetFileDescriptor?,
    ): LoadedSound {
        loaded?.takeIf { it.key == key }?.let { return it }
        loaded?.let { runCatching { soundPool.unload(it.soundId) } }
        loaded = null
        val next = withContext(Dispatchers.IO) {
            val descriptor = openDescriptor() ?: error("音效不可用")
            descriptor.use { afd ->
                val soundId = awaitLoaded { soundPool.load(afd, 1) }
                LoadedSound(key, soundId, readDuration(afd))
            }
        }
        loaded = next
        return next
    }

    /**
     * 等待 SoundPool 解码完成；等待期间可被取消。
     *
     * 注意：不能依赖“回调里的 sampleId 必须等于本地先记录的 id”——
     * 小文件在 load() 返回后主线程可能立刻派发完成回调，与赋值存在竞态，
     * 一旦漏掉回调就会永远挂起（表现为滑卡后卡住）。这里在 load 前先装好监听，
     * 且串行化（mutex）保证同一时刻只有一个待加载项，收到第一个回调即完成。
     */
    private suspend fun awaitLoaded(startLoad: () -> Int): Int {
        val generation = ++loadGeneration
        var expectedId = -1
        val completed = AtomicBoolean(false)
        return suspendCancellableCoroutine { continuation ->
            soundPool.setOnLoadCompleteListener { _, sampleId, status ->
                if (generation != loadGeneration) return@setOnLoadCompleteListener
                if (expectedId != -1 && sampleId != expectedId) return@setOnLoadCompleteListener
                if (!completed.compareAndSet(false, true)) return@setOnLoadCompleteListener
                runCatching { soundPool.setOnLoadCompleteListener(null) }
                if (!continuation.isActive) return@setOnLoadCompleteListener
                if (status == 0) {
                    continuation.resume(sampleId)
                } else {
                    continuation.resumeWithException(IllegalStateException("音效加载失败"))
                }
            }
            val soundId = try {
                startLoad()
            } catch (error: Exception) {
                if (completed.compareAndSet(false, true) && generation == loadGeneration) {
                    runCatching { soundPool.setOnLoadCompleteListener(null) }
                }
                if (continuation.isActive) continuation.resumeWithException(error)
                return@suspendCancellableCoroutine
            }
            expectedId = soundId
            if (soundId == 0 && completed.compareAndSet(false, true)) {
                if (generation == loadGeneration) {
                    runCatching { soundPool.setOnLoadCompleteListener(null) }
                }
                if (continuation.isActive) {
                    continuation.resumeWithException(IllegalStateException("音效加载失败"))
                }
            }
            continuation.invokeOnCancellation {
                if (generation == loadGeneration) {
                    runCatching { soundPool.setOnLoadCompleteListener(null) }
                }
            }
        }
    }

    /** 时长只在首次加载时读取一次（SoundPool 本身不提供时长）。 */
    private fun readDuration(descriptor: AssetFileDescriptor): Long = runCatching {
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(descriptor.fileDescriptor, descriptor.startOffset, descriptor.length)
            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
        } finally {
            runCatching { retriever.release() }
        }
    }.getOrDefault(0L)

    private data class LoadedSound(val key: String, val soundId: Int, val durationMs: Long)

    private companion object {
        /** 同时可播放的音效流数：连续快速滑动时新音效不掐断上一段。 */
        const val MAX_STREAMS = 4

        /** 预热的最长等待：SoundPool 异常不回调时不能永久占用互斥锁。 */
        const val PRELOAD_TIMEOUT_MS = 1500L
    }
}
