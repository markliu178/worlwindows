package worlwindow.app.feedback

import android.content.Context
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager

/**
 * 振动反馈（第 9 层，需求 一.11、五.9、十）。
 *
 * 使用 VIBRATE 权限；操作时短促振动一次；开关由调用方按设置判断
 * （振动开关默认开）。Android 12+ 走 VibratorManager，旧版本走系统服务。
 */
class VibrationFeedback(context: Context) {

    private val vibrator: Vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        val manager = context.applicationContext
            .getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager
        manager.defaultVibrator
    } else {
        @Suppress("DEPRECATION")
        context.applicationContext.getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
    }

    /** 振动一次（开关已由调用方判断）；无振动器时静默忽略。 */
    fun vibrate(durationMs: Long = VIBRATION_DURATION_MS) {
        runCatching {
            if (vibrator.hasVibrator()) {
                vibrator.vibrate(
                    VibrationEffect.createOneShot(
                        durationMs,
                        VibrationEffect.DEFAULT_AMPLITUDE,
                    ),
                )
            }
        }
    }

    private companion object {
        /** 单次操作反馈时长：轻且可感知。 */
        const val VIBRATION_DURATION_MS = 18L
    }
}
