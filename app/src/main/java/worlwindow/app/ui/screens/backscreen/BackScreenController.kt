package worlwindow.app.ui.screens.backscreen

import android.content.Context
import android.content.Intent
import worlwindow.app.util.AppLog
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import worlwindow.app.service.BackScreenStudyService

/**
 * 背屏学习模式控制器（第 10 层，需求 九）。
 *
 * 不设总开关（需求 九.1）：仅当应用处于前台、且正在进行卡片学习时手机熄屏锁屏，
 * 由 [onScreenOff] 自动进入；其他场景不进入。
 *
 * 职责：
 * - 维护 [active] 状态流，卡片页 ViewModel 据此启动/停止背屏学习循环；
 * - 进入时启动前台服务（运行通知 + 保持唤醒），退出时停止服务；
 * - 把音量下键事件转发给卡片页（[volumeDownEvents]），仅快速学习开启时由卡片页处理。
 *
 * 解锁（[onUnlocked]）、应用离开前台（[onAppForeground] false）、学习会话结束
 * （[onStudySessionActive] false）都会立即退出。
 */
class BackScreenController(context: Context) {

    private val appContext = context.applicationContext

    private val _active = MutableStateFlow(false)

    /** 是否处于背屏学习模式。 */
    val active: StateFlow<Boolean> = _active.asStateFlow()

    private val _volumeDownEvents = MutableSharedFlow<Unit>(extraBufferCapacity = 4)

    /** 音量下键事件（锁屏/黑屏期间），由卡片页 ViewModel 消费。 */
    val volumeDownEvents: SharedFlow<Unit> = _volumeDownEvents

    @Volatile
    private var appForeground = false

    @Volatile
    private var sessionActive = false

    /**
     * 快速学习是否开启（由卡片页同步）。
     * 背屏学习只在“快速学习开启 + 锁屏”时进入；关闭后立即退出。
     */
    @Volatile
    var quickLearnEnabled: Boolean = false
        set(value) {
            field = value
            if (!value) exit()
        }

    /** 应用前后台切换（Activity onStart/onStop）。离开前台时退出背屏模式。 */
    fun onAppForeground(foreground: Boolean) {
        appForeground = foreground
        if (!foreground) exit()
    }

    /** 卡片学习会话是否进行中（CardViewModel 建立/结束时同步）。 */
    fun onStudySessionActive(active: Boolean) {
        sessionActive = active
        if (!active) exit()
    }

    /** 熄屏：应用在前台、学习会话进行中且快速学习开启时进入背屏模式。 */
    fun onScreenOff() {
        if (appForeground && sessionActive && quickLearnEnabled) enter()
    }

    /** 解锁/用户回到应用：立即退出（需求 九.3）。 */
    fun onUnlocked() = exit()

    /** 音量下键：仅在背屏模式且快速学习开启时消费事件并标记“不认识”（需求 九.5）。 */
    fun onVolumeKeyDown(): Boolean {
        if (!_active.value || !quickLearnEnabled) return false
        _volumeDownEvents.tryEmit(Unit)
        return true
    }

    /** 前台服务被系统回收：同步退出。 */
    fun onServiceStopped() {
        _active.value = false
    }

    // ------------------------------------------------------------------ 内部

    private fun enter() {
        if (_active.value) return
        // 双重保险：快速学习关闭时不进入（onScreenOff 已判断，防止其它调用路径绕过）。
        if (!quickLearnEnabled) return
        _active.value = true
        try {
            ContextCompat.startForegroundService(
                appContext,
                Intent(appContext, BackScreenStudyService::class.java),
            )
        } catch (error: Exception) {
            // 系统限制后台启动前台服务等场景：放弃进入，不影响普通模式。
            AppLog.w(TAG, "无法启动背屏学习前台服务", error)
            _active.value = false
        }
    }

    private fun exit() {
        if (!_active.value) return
        _active.value = false
        runCatching {
            appContext.stopService(Intent(appContext, BackScreenStudyService::class.java))
        }
    }

    private companion object {
        const val TAG = "BackScreenController"
    }
}
