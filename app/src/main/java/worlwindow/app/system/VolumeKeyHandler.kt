package worlwindow.app.system

import android.content.Context
import android.content.Intent
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Build
import android.view.KeyEvent

/**
 * 锁屏音量键处理（第 10 层，需求 九.5、清单 8.3）。
 *
 * 两路接入，互为降级：
 * 1. [MediaSession]：背屏模式期间作为活跃媒体会话接收按键事件；部分系统/厂商 ROM
 *    在熄屏时把音量键事件派发给活跃媒体会话，此路径覆盖“黑屏”场景；
 * 2. Activity.dispatchKeyEvent：亮屏且应用位于锁屏之上时直接收到按键
 *    （见 MainActivity.dispatchKeyEvent → BackScreenController.onVolumeKeyDown）。
 *
 * 只响应音量下键；不申请任何权限，不使用无障碍。
 */
class VolumeKeyHandler(context: Context) {

    private val appContext = context.applicationContext
    private var session: MediaSession? = null

    /** 开始监听；[onVolumeDown] 在音量下键按下时回调（主线程）。 */
    fun start(onVolumeDown: () -> Unit) {
        stop()
        val created = MediaSession(appContext, SESSION_TAG)
        created.setCallback(object : MediaSession.Callback() {
            override fun onMediaButtonEvent(mediaButtonEvent: Intent): Boolean {
                val event = extractKeyEvent(mediaButtonEvent)
                if (event != null &&
                    event.keyCode == KeyEvent.KEYCODE_VOLUME_DOWN &&
                    event.action == KeyEvent.ACTION_DOWN &&
                    event.repeatCount == 0
                ) {
                    onVolumeDown()
                    return true
                }
                return super.onMediaButtonEvent(mediaButtonEvent)
            }
        })
        // 播放状态置为“播放中”，使本会话成为系统当前的媒体按键目标。
        created.setPlaybackState(
            PlaybackState.Builder()
                .setState(PlaybackState.STATE_PLAYING, PlaybackState.PLAYBACK_POSITION_UNKNOWN, 1f)
                .build(),
        )
        created.isActive = true
        session = created
    }

    fun stop() {
        session?.let { current ->
            runCatching {
                current.isActive = false
                current.setCallback(null)
                current.release()
            }
        }
        session = null
    }

    private fun extractKeyEvent(intent: Intent): KeyEvent? {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(Intent.EXTRA_KEY_EVENT, KeyEvent::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra(Intent.EXTRA_KEY_EVENT)
        }
    }

    private companion object {
        const val SESSION_TAG = "WorlWindowBackScreen"
    }
}
