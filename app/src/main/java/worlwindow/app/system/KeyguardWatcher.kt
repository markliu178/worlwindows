package worlwindow.app.system

import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.core.content.ContextCompat

/**
 * 锁屏监听（第 10 层，需求 九.2–九.3）。
 *
 * - 熄屏（ACTION_SCREEN_OFF）：由调用方结合“应用在前台”决定是否进入背屏学习模式；
 * - 解锁（ACTION_USER_PRESENT，或亮屏时锁屏已不存在）：通知调用方退出背屏模式。
 *
 * 不申请任何权限；广播接收器随 Activity 前台生命周期注册与注销。
 */
class KeyguardWatcher(context: Context) {

    private val appContext = context.applicationContext
    private val keyguardManager =
        appContext.getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager

    private var receiver: BroadcastReceiver? = null

    /** 是否处于锁屏状态（锁屏界面存在即算，含非安全锁屏）。 */
    fun isKeyguardLocked(): Boolean = runCatching { keyguardManager.isKeyguardLocked }.getOrDefault(false)

    fun start(
        onScreenOff: () -> Unit,
        onUnlocked: () -> Unit,
    ) {
        stop()
        val registered = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                when (intent.action) {
                    Intent.ACTION_SCREEN_OFF -> onScreenOff()
                    Intent.ACTION_USER_PRESENT -> onUnlocked()
                    // 亮屏后若已无锁屏（例如未设置锁屏），视为用户回到应用。
                    Intent.ACTION_SCREEN_ON -> if (!isKeyguardLocked()) onUnlocked()
                }
            }
        }
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_USER_PRESENT)
        }
        // 仅接收受保护的系统广播，使用 EXPORTED 以兼容 Android 14 的接收器导出要求。
        ContextCompat.registerReceiver(
            appContext,
            registered,
            filter,
            ContextCompat.RECEIVER_EXPORTED,
        )
        receiver = registered
    }

    fun stop() {
        receiver?.let { runCatching { appContext.unregisterReceiver(it) } }
        receiver = null
    }
}
