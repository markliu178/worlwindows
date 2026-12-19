package worlwindow.app.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import worlwindow.app.MainActivity
import worlwindow.app.R
import worlwindow.app.WorlWindowApplication
import worlwindow.app.system.VolumeKeyHandler

/**
 * 背屏学习前台服务（第 10 层，需求 九.8、九.10、十五.8）。
 *
 * - 显示“背屏学习运行中”通知（需求 九.10）；
 * - 持有部分唤醒锁，熄屏期间学习循环、发音与 TTS 不被休眠中断；
 * - 注册 [VolumeKeyHandler]，在锁屏/黑屏期间接收音量下键；
 * - 监听解锁广播，解锁后立即通知控制器退出（需求 九.3）。
 *
 * 学习循环本身运行在卡片页 ViewModel 中（复用第 6 层状态机与第 9 层发音），
 * 本服务只负责“让设备保持唤醒 + 通知 + 按键转发”，不显示任何界面（需求 九.4）。
 */
class BackScreenStudyService : Service() {

    private var wakeLock: PowerManager.WakeLock? = null

    /**
     * 在 onCreate 中创建：Service 对象先被构造、后 attach 上下文，
     * 字段初始化阶段用 `this` 访问 applicationContext 会空指针（历史崩溃）。
     */
    private var volumeKeys: VolumeKeyHandler? = null
    private var unlockReceiver: BroadcastReceiver? = null

    private val controller
        get() = (application as WorlWindowApplication).container.backScreenController

    override fun onCreate() {
        super.onCreate()
        startInForeground()
        acquireWakeLock()
        val keys = VolumeKeyHandler(this)
        keys.start { controller.onVolumeKeyDown() }
        volumeKeys = keys

        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (intent.action == Intent.ACTION_USER_PRESENT) controller.onUnlocked()
            }
        }
        ContextCompat.registerReceiver(
            this,
            receiver,
            IntentFilter(Intent.ACTION_USER_PRESENT),
            ContextCompat.RECEIVER_EXPORTED,
        )
        unlockReceiver = receiver
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            controller.onUnlocked()
            stopSelf()
            return START_NOT_STICKY
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        unlockReceiver?.let { runCatching { unregisterReceiver(it) } }
        unlockReceiver = null
        volumeKeys?.stop()
        volumeKeys = null
        releaseWakeLock()
        // 系统回收或 stopService：同步退出背屏模式。
        controller.onServiceStopped()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    // ------------------------------------------------------------------ 内部

    private fun startInForeground() {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ID,
                getString(R.string.backscreen_notification_channel),
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = getString(R.string.backscreen_notification_text)
                setShowBadge(false)
            },
        )

        val openApp = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val stop = PendingIntent.getService(
            this,
            1,
            Intent(this, BackScreenStudyService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val notification: Notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(getString(R.string.backscreen_notification_title))
            .setContentText(getString(R.string.backscreen_notification_text))
            .setContentIntent(openApp)
            .setOngoing(true)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .addAction(0, getString(R.string.backscreen_notification_stop), stop)
            .build()

        // Android 14 起前台服务必须声明类型；本服务属 specialUse（锁屏黑屏学习）。
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE,
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun acquireWakeLock() {
        if (wakeLock?.isHeld == true) return
        val power = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, WAKE_LOCK_TAG).apply {
            setReferenceCounted(false)
            // 兜底超时：超长时由系统自动释放，避免忘记释放时一直耗电。
            acquire(WAKE_LOCK_TIMEOUT_MS)
        }
    }

    private fun releaseWakeLock() {
        wakeLock?.let { lock ->
            runCatching { if (lock.isHeld) lock.release() }
        }
        wakeLock = null
    }

    companion object {
        const val CHANNEL_ID = "backscreen_study"
        const val NOTIFICATION_ID = 1001
        private const val ACTION_STOP = "worlwindow.app.action.STOP_BACKSCREEN_STUDY"
        private const val WAKE_LOCK_TAG = "WorlWindow:BackScreenStudy"

        /** 唤醒锁兜底超时（12 小时），远超单次背屏学习时长。 */
        private const val WAKE_LOCK_TIMEOUT_MS = 12 * 60 * 60 * 1000L
    }
}
