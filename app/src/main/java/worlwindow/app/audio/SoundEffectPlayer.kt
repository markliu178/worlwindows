package worlwindow.app.audio

import android.content.Context
import android.content.res.AssetFileDescriptor
import android.media.AudioAttributes
import android.media.MediaMetadataRetriever
import android.media.SoundPool
import android.net.Uri
import android.os.SystemClock
import androidx.annotation.RawRes
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * 滑动音效播放器（第 9 层，需求 五.8、十.8）。
 *
 * 用 SoundPool 预解码后播放。所有 SoundPool 调用与播放状态都跑在同一条 worker 线程上：
 * 天然串行，不再需要互斥锁，也不占用主线程（音效不再与换卡动画争帧）。
 *
 * 播放语义（「一定有声音」与「绝不叠音」同时成立）：
 * - 单流上限：任何时刻最多一路音效，绝不多路叠音；
 * - 播放中的触发合并为至多一个「待播」，当前一声结束后补播一次；
 * - 同一次手势的连锁调用（[SwipeSoundGate] 的重触发窗口内）直接合并；
 * - 加载未完成时请求照常登记：调用方超时/取消也不会丢声，加载完成后补播；
 * - 旧采样在播放中不卸载，等流结束后再卸载；
 * - [preloadRaw]/[preloadUri] 预热；[release] 停止并卸载。
 */
class SoundEffectPlayer(context: Context) {

    private val appContext = context.applicationContext

    /** 专用单线程：SoundPool 的加载、播放、停止、卸载全部在这里串行执行。 */
    private val worker = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "swipe-sound").apply { isDaemon = true }
    }.asCoroutineDispatcher()
    private val scope = CoroutineScope(SupervisorJob() + worker)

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

    // ------------------------------------------------ 只在 worker 线程读写的状态

    private var loaded: LoadedSound? = null

    /** 已换成新音效、但旧采样还在播放：等流结束后再卸载。 */
    private var retiredSoundId: Int? = null

    /** 播放决策：单流上限、待播合并、重触发窗口。 */
    private val gate = SwipeSoundGate()

    /** 当前正在播放的流；0 表示没有。 */
    private var activeStreamId = 0

    /** 当前一声结束的定时检查。 */
    private var endJob: Job? = null

    /** 加载代数：超时取消后旧文件的完成回调不得干扰新的加载监听。 */
    @Volatile
    private var loadGeneration = 0

    // ------------------------------------------------------------------ 对外接口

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

    /**
     * 等待音效（含合并的补播）播放完。
     *
     * 单词发音在滑动音效之后开始，两套音频引擎不并发。
     */
    suspend fun awaitIdle() {
        while (true) {
            val wait = withContext(worker) {
                val now = SystemClock.uptimeMillis()
                val remaining = (gate.activeUntil - now).coerceAtLeast(0L)
                when {
                    remaining > 0L -> remaining
                    // 结束任务马上会补播待播的一下：再等一拍。
                    gate.pending -> 1L
                    else -> 0L
                }
            }
            if (wait <= 0L) return
            delay(wait)
        }
    }

    /** 停止并卸载当前音效（退出学习时调用）；播放器本身可继续使用。 */
    fun release() {
        scope.launch { releaseLocked() }
    }

    // ------------------------------------------------------------------ 内部

    /**
     * 播放请求交给 worker 独立执行：调用方超时/取消（如 600ms 超时）
     * 只取消等待，不会丢掉这次声音，worker 仍会在加载完成后补播。
     *
     * @return 音效时长（毫秒），供快速学习推进计时（需求 八.5）。
     */
    private suspend fun play(
        key: String,
        openDescriptor: () -> AssetFileDescriptor?,
    ): Long {
        val result = CompletableDeferred<Long>()
        scope.launch {
            try {
                val sound = ensureLoaded(key, openDescriptor)
                requestPlayLocked(sound)
                result.complete(sound.durationMs)
            } catch (error: Throwable) {
                // 加载/播放失败按静音处理，不影响调用方流程。
                result.complete(0L)
            }
        }
        return result.await()
    }

    /** 预热：失败静默，正式播放时会重试。 */
    private suspend fun preload(
        key: String,
        openDescriptor: () -> AssetFileDescriptor?,
    ) {
        scope.launch {
            try {
                withTimeoutOrNull(PRELOAD_TIMEOUT_MS) { ensureLoaded(key, openDescriptor) }
            } catch (error: CancellationException) {
                // 超时取消：放弃这次预热，正式播放时重试。
            } catch (error: Throwable) {
                // 预热失败静默。
            }
        }.join()
    }

    /**
     * 取已加载音效，必要时解码加载（只在 worker 线程调用）。
     *
     * 旧采样若还在播放，不立即卸载，交给 [onSoundEndedLocked] 在流结束后卸载。
     */
    private suspend fun ensureLoaded(
        key: String,
        openDescriptor: () -> AssetFileDescriptor?,
    ): LoadedSound {
        loaded?.takeIf { it.key == key }?.let { return it }
        val previous = loaded
        loaded = null
        val descriptor = openDescriptor() ?: error("音效不可用")
        val next = descriptor.use { afd ->
            val soundId = awaitLoaded { soundPool.load(afd, 1) }
            LoadedSound(key, soundId, readDuration(afd))
        }
        loaded = next
        if (previous != null) {
            if (SystemClock.uptimeMillis() < gate.activeUntil) {
                retiredSoundId?.let { runCatching { soundPool.unload(it) } }
                retiredSoundId = previous.soundId
            } else {
                runCatching { soundPool.unload(previous.soundId) }
            }
        }
        return next
    }

    /** 收到一次播放请求（只在 worker 线程调用）：要么立即播，要么合并为待播。 */
    private fun requestPlayLocked(sound: LoadedSound) {
        val now = SystemClock.uptimeMillis()
        if (!gate.onTrigger(now)) return
        startLocked(sound, now)
    }

    private fun startLocked(sound: LoadedSound, now: Long) {
        val streamId = soundPool.play(sound.soundId, 1f, 1f, 1, 0, 1f)
        if (streamId == 0) return
        activeStreamId = streamId
        gate.onStarted(
            now = now,
            durationMs = sound.durationMs.takeIf { it > 0L } ?: FALLBACK_DURATION_MS,
        )
        scheduleEndLocked()
    }

    /** SoundPool 没有播放完成回调：按已知时长安排一次结束检查。 */
    private fun scheduleEndLocked() {
        endJob?.cancel()
        val remaining = (gate.activeUntil - SystemClock.uptimeMillis()).coerceAtLeast(0L)
        endJob = scope.launch {
            delay(remaining)
            onSoundEndedLocked()
        }
    }

    private fun onSoundEndedLocked() {
        val now = SystemClock.uptimeMillis()
        if (now < gate.activeUntil) return
        activeStreamId = 0
        retiredSoundId?.let { runCatching { soundPool.unload(it) } }
        retiredSoundId = null
        if (gate.onEnded(now)) {
            loaded?.let { startLocked(it, now) }
        }
    }

    private fun releaseLocked() {
        endJob?.cancel()
        endJob = null
        runCatching { soundPool.autoPause() }
        if (activeStreamId != 0) {
            runCatching { soundPool.stop(activeStreamId) }
            activeStreamId = 0
        }
        gate.reset()
        loaded?.let { runCatching { soundPool.unload(it.soundId) } }
        loaded = null
        retiredSoundId?.let { runCatching { soundPool.unload(it) } }
        retiredSoundId = null
    }

    /**
     * 等待 SoundPool 解码完成；等待期间可被取消。
     *
     * 注意：不能依赖“回调里的 sampleId 必须等于本地先记录的 id”——
     * 小文件在 load() 返回后主线程可能立刻派发完成回调，与赋值存在竞态，
     * 一旦漏掉回调就会永远挂起。这里在 load 前先装好监听，
     * 且同一线程串行加载，保证同一时刻只有一个待加载项，收到第一个回调即完成。
     */
    private suspend fun awaitLoaded(startLoad: () -> Int): Int {
        val generation = ++loadGeneration
        val expectedId = AtomicInteger(-1)
        val completed = AtomicBoolean(false)
        return suspendCancellableCoroutine { continuation ->
            soundPool.setOnLoadCompleteListener { _, sampleId, status ->
                if (generation != loadGeneration) return@setOnLoadCompleteListener
                val expected = expectedId.get()
                if (expected != -1 && sampleId != expected) return@setOnLoadCompleteListener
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
            expectedId.set(soundId)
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
        /**
         * 平台层流上限：播放决策已保证同一时刻只有一路，
         * 这里设为 1 作为第二道保险，任何意外的并发请求都不会叠音。
         */
        const val MAX_STREAMS = 1

        /** 预热的最长等待：SoundPool 异常不回调时不能永久占用 worker。 */
        const val PRELOAD_TIMEOUT_MS = 1500L

        /** 元数据读不到时长时的保守估计，避免误判为“已播完”而叠音。 */
        const val FALLBACK_DURATION_MS = 300L
    }
}

/**
 * 滑动音效的播放决策（纯逻辑，可单测）。
 *
 * - 单流上限：播放期间不会同时再开一路；
 * - 待播合并：播放期间的多次触发只保留一个 [pending]，结束后补播一次；
 * - 重触发窗口：窗口内的重复触发视为同一次手势的连锁调用，直接合并。
 */
internal class SwipeSoundGate(
    private val retriggerWindowMs: Long = DEFAULT_RETRIGGER_WINDOW_MS,
) {

    /** 当前这一声预计结束的时刻（uptimeMillis）；0 表示空闲。 */
    var activeUntil: Long = 0L
        private set

    /** 播放期间是否有一个待播请求。 */
    var pending: Boolean = false
        private set

    private var lastStartedAt: Long? = null

    /** 收到一次播放请求：返回是否应立即播放。 */
    fun onTrigger(now: Long): Boolean {
        lastStartedAt?.let { if (now - it < retriggerWindowMs) return false }
        if (now < activeUntil) {
            pending = true
            return false
        }
        lastStartedAt = now
        return true
    }

    /** 一声已经开始，记录其时长。 */
    fun onStarted(now: Long, durationMs: Long) {
        activeUntil = now + durationMs.coerceAtLeast(1L)
    }

    /** 当前一声自然结束：返回是否应补播待播的一下。 */
    fun onEnded(now: Long): Boolean {
        if (now < activeUntil) return false
        activeUntil = 0L
        if (!pending) return false
        pending = false
        lastStartedAt = now
        return true
    }

    fun reset() {
        activeUntil = 0L
        pending = false
        lastStartedAt = null
    }

    private companion object {
        /** 同一次手势的连锁调用窗口。 */
        const val DEFAULT_RETRIGGER_WINDOW_MS = 40L
    }
}
