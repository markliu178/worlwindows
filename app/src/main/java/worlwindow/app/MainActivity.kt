package worlwindow.app

import android.content.res.Configuration
import android.graphics.drawable.ColorDrawable
import android.os.Build
import android.os.Bundle
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.toArgb
import worlwindow.app.data.settings.AppSettings
import worlwindow.app.data.settings.DarkMode
import worlwindow.app.system.KeyguardWatcher
import worlwindow.app.ui.navigation.WorlWindowNavHost
import worlwindow.app.ui.theme.AppBackground
import worlwindow.app.ui.theme.WorlWindowTheme
import worlwindow.app.ui.theme.deriveColorScheme


class MainActivity : ComponentActivity() {

    private lateinit var container: worlwindow.app.data.AppContainer

    /** 锁屏监听（第 10 层）：随 Activity 生命周期注册，用于背屏学习模式的进入与退出。 */
    private val keyguardWatcher by lazy { KeyguardWatcher(this) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Android 12+：启动窗完全透明（无底色、无图标）；首帧一就绪立刻移除启动窗，
        // 不播放系统退出/交叉淡入动画，避免任何额外的动画等待。
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            splashScreen.setOnExitAnimationListener { provider -> provider.remove() }
        }
        container = (application as WorlWindowApplication).container
        // 首帧外观直接取镜像：不必等 Room 设置查询返回，避免先画默认底色再切真实底色。
        val initialAppearance = container.settingsRepository.cachedAppearance()
        // 启动窗透明后，应用窗口自身的底色就是冷启动期间唯一可见的底色：
        // 同步设为真实外观推导出的页面底色（含自定义底色），避免首帧颜色跳变或透出黑底。
        val startupDark = when (initialAppearance.darkMode) {
            DarkMode.SYSTEM ->
                (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
                    Configuration.UI_MODE_NIGHT_YES
            DarkMode.LIGHT -> false
            DarkMode.DARK -> true
        }
        val startupBackground =
            deriveColorScheme(initialAppearance.baseColorFor(startupDark), startupDark).background
        window.setBackgroundDrawable(ColorDrawable(startupBackground.toArgb()))
        enableEdgeToEdge()

        // 背屏学习模式（需求 九.2–九.3）：熄屏时若应用在前台且正在学习则进入；解锁即退出。
        keyguardWatcher.start(
            onScreenOff = { container.backScreenController.onScreenOff() },
            onUnlocked = { container.backScreenController.onUnlocked() },
        )

        setContent {
            // 外观设置（第 12 层，需求 十四.3–十四.4）：底色、图片背景、遮罩与夜间模式。
            val settings by container.settingsRepository.observe()
                .collectAsState(initial = AppSettings(appearance = initialAppearance))
            val systemDark = androidx.compose.foundation.isSystemInDarkTheme()
            // 夜间模式开关（查词 Tab 右上角）与详情页深色适配读取同一个结果。
            val darkTheme = when (settings.appearance.darkMode) {
                worlwindow.app.data.settings.DarkMode.SYSTEM -> systemDark
                worlwindow.app.data.settings.DarkMode.LIGHT -> false
                worlwindow.app.data.settings.DarkMode.DARK -> true
            }
            WorlWindowTheme(darkTheme = darkTheme, appearance = settings.appearance) {
                AppBackground(appearance = settings.appearance) {
                    WorlWindowNavHost()
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        container.backScreenController.onAppForeground(true)
    }

    override fun onResume() {
        super.onResume()
        // 回到应用且锁屏已不存在（含未设置锁屏的设备）：立即退出背屏学习模式（需求 九.3）。
        if (!keyguardWatcher.isKeyguardLocked()) {
            container.backScreenController.onUnlocked()
        }
    }

    override fun onStop() {
        // 熄屏导致的 onStop 不算离开前台（背屏模式需要在此期间继续运行）；
        // 亮屏下离开应用则退出背屏模式（需求 九.2：仅前台锁屏进入）。
        val interactive = (getSystemService(POWER_SERVICE) as android.os.PowerManager).isInteractive
        if (interactive) {
            container.backScreenController.onAppForeground(false)
        }
        super.onStop()
    }

    override fun onDestroy() {
        keyguardWatcher.stop()
        container.backScreenController.onAppForeground(false)
        super.onDestroy()
    }

    /** 音量下键：背屏模式且快速学习开启时标记“不认识”并消费事件（需求 九.5）。 */
    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode == KeyEvent.KEYCODE_VOLUME_DOWN && container.backScreenController.onVolumeKeyDown()) {
            return true
        }
        return super.onKeyDown(keyCode, event)
    }
}


