package worlwindow.app.audio

import android.content.Context
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale
import java.util.UUID

/**
 * 系统中文 TTS 朗读器（第 10 层，需求 九.7、一.7）。
 *
 * 仅背屏学习模式使用：用手机自带 TTS 读取第一个中文翻译。
 * 普通模式绝不创建 TTS 引擎（需求 一.7）。
 * 无可用中文 TTS 或语音包时静音，不提示（需求 九.7）。
 */
class SystemTtsSpeaker(context: Context) {

    private val appContext = context.applicationContext
    private val mutex = Mutex()

    /** 懒创建：首次 speak 时才初始化引擎。 */
    private var engine: TextToSpeech? = null

    /**
     * 朗读 [text]，挂起直到朗读结束；返回是否成功朗读。
     * 引擎初始化失败、无中文语音包或合成失败时返回 false（静音，不提示）。
     */
    suspend fun speak(text: String): Boolean {
        val content = text.trim()
        if (content.isEmpty()) return false
        return mutex.withLock {
            val tts = ensureEngine() ?: return false
            val locale = Locale.SIMPLIFIED_CHINESE
            if (runCatching { tts.isLanguageAvailable(locale) }.getOrDefault(-1) <
                TextToSpeech.LANG_AVAILABLE
            ) {
                return false
            }
            if (runCatching { tts.setLanguage(locale) }.getOrDefault(-1) < 0) return false

            val targetId = UUID.randomUUID().toString()
            val finished = CompletableDeferred<Boolean>()
            runCatching {
                tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(utteranceId: String) = Unit

                    override fun onDone(utteranceId: String) {
                        if (utteranceId == targetId) finished.complete(true)
                    }

                    @Deprecated("Deprecated in Java")
                    override fun onError(utteranceId: String) {
                        if (utteranceId == targetId) finished.complete(false)
                    }

                    override fun onError(utteranceId: String, errorCode: Int) {
                        if (utteranceId == targetId) finished.complete(false)
                    }
                })
            }
            val queued = runCatching {
                tts.speak(content, TextToSpeech.QUEUE_FLUSH, null, targetId)
            }.getOrDefault(TextToSpeech.ERROR) == TextToSpeech.SUCCESS
            if (!queued) return false
            try {
                withTimeout(estimateTimeoutMs(content)) { finished.await() }
                true
            } catch (timeout: TimeoutCancellationException) {
                // 引擎无回调（个别厂商 TTS 不回调）：按超时结束，不打断后续流程。
                runCatching { tts.stop() }
                true
            }
        }
    }

    /** 立即停止朗读（退出背屏模式、切换卡片）。 */
    fun stop() {
        runCatching { engine?.stop() }
    }

    /** 释放引擎（应用退出时可选调用）。 */
    fun release() {
        runCatching {
            engine?.stop()
            engine?.shutdown()
        }
        engine = null
    }

    private suspend fun ensureEngine(): TextToSpeech? {
        engine?.let { return it }
        val ready = CompletableDeferred<Boolean>()
        val created = runCatching {
            TextToSpeech(appContext) { status -> ready.complete(status == TextToSpeech.SUCCESS) }
        }.getOrNull() ?: return null
        val ok = withTimeoutOrNull(INIT_TIMEOUT_MS) { ready.await() } ?: false
        return if (ok) {
            engine = created
            created
        } else {
            runCatching { created.shutdown() }
            null
        }
    }

    /** 回调超时估算：每字 600ms，最少 4 秒，最多 60 秒。 */
    private fun estimateTimeoutMs(text: String): Long =
        (text.length * 600L).coerceIn(4_000L, 60_000L)

    private companion object {
        const val INIT_TIMEOUT_MS = 5_000L
    }
}
