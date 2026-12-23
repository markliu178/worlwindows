package worlwindow.app

import android.os.Bundle
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import kotlinx.coroutines.delay
import worlwindow.app.data.settings.AppSettings
import worlwindow.app.system.KeyguardWatcher
import worlwindow.app.ui.navigation.WorlWindowNavHost
import worlwindow.app.ui.theme.AppBackground
import worlwindow.app.ui.theme.WorlWindowTheme
import worlwindow.app.ui.web.WebViewWarmer

class MainActivity : ComponentActivity() {

    private lateinit var container: worlwindow.app.data.AppContainer

    /** 锁屏监听（第 10 层）：随 Activity 生命周期注册，用于背屏学习模式的进入与退出。 */
    private val keyguardWatcher by lazy { KeyguardWatcher(this) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        container = (application as WorlWindowApplication).container
        enableEdgeToEdge()

        // 背屏学习模式（需求 九.2–九.3）：熄屏时若应用在前台且正在学习则进入；解锁即退出。
        keyguardWatcher.start(
            onScreenOff = { container.backScreenController.onScreenOff() },
            onUnlocked = { container.backScreenController.onUnlocked() },
        )

        setContent {
            // 外观设置（第 12 层，需求 十四.3–十四.4）：底色、图片背景、遮罩与夜间模式。
            val settings by container.settingsRepository.observe()
                .collectAsState(initial = AppSettings())
            val systemDark = androidx.compose.foundation.isSystemInDarkTheme()
            // 夜间模式开关（查词 Tab 右上角）与详情页深色适配读取同一个结果。
            val darkTheme = when (settings.appearance.darkMode) {
                worlwindow.app.data.settings.DarkMode.SYSTEM -> systemDark
                worlwindow.app.data.settings.DarkMode.LIGHT -> false
                worlwindow.app.data.settings.DarkMode.DARK -> true
            }
            WorlWindowTheme(darkTheme = darkTheme, appearance = settings.appearance) {
                AppBackground(appearance = settings.appearance) {
                    Box(Modifier.fillMaxSize()) {
                        // 启动后空闲时预热 WebView 渲染进程，并常驻到 Activity 结束：
                        // 挂在 NavHost 之外，进入详情时不会随搜索页销毁。
                        var warmWebView by remember { mutableStateOf(false) }
                        LaunchedEffect(Unit) {
                            delay(WEBVIEW_WARM_DELAY_MS)
                            warmWebView = true
                        }
                        if (warmWebView) WebViewWarmer()
                        WorlWindowNavHost()
                    }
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

/** 等首帧稳定后再创建预热 WebView，避免拖慢启动。 */
private const val WEBVIEW_WARM_DELAY_MS = 500L
