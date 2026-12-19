package worlwindow.app.ui.components

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.unit.dp

/**
 * 应用图标集（第 12 层，需求 14.6–14.9、14.11）。
 *
 * Material Symbols 风格线性图标：24dp 栅格、2dp 线宽、圆角端点与圆角连接；
 * 默认线性，选中/激活使用填充版本（[filled] 系列）。
 * 路径为本项目按需求语义自绘（线性描边），随 GPL-3.0 分发，无第三方版权问题。
 * 危险操作图标形状与全局一致，仅以警示色区分（需求 14.10）。
 */
object AppIcons {

    // ------------------------------------------------------------- 导航与通用

    /** 返回。 */
    val Back: ImageVector by lazy { line("app_back", "M15,5 L8,12 L15,19") }

    /** 搜索（放大镜叠加小词条/书页）。 */
    val Search: ImageVector by lazy {
        line("app_search", "M5,4 h8 l4,4 v12 h-12 z M13,4 v4 h4", "M9.5,13 a2.8,2.8 0 1,0 5.6,0 a2.8,2.8 0 1,0 -5.6,0 M13.5,15.5 l3.2,3.2")
    }

    /** 清空输入/关闭。 */
    val Close: ImageVector by lazy { line("app_close", "M6,6 L18,18 M18,6 L6,18") }

    /** 清除全部历史（圆润简约的垃圾桶：盖子、提手、收腰桶身、两条内线）。 */
    val ClearHistory: ImageVector by lazy {
        line(
            "app_clear_history",
            "M5,7 H19",
            "M9.5,7 V5.6 A1.6,1.6 0 0 1 11.1,4 H12.9 A1.6,1.6 0 0 1 14.5,5.6 V7",
            "M7,7 L7.8,18.8 A2,2 0 0 0 9.8,20.8 H14.2 A2,2 0 0 0 16.2,18.8 L17,7",
            "M10.5,10.6 V16.8",
            "M13.5,10.6 V16.8",
        )
    }

    /** 单条删除。 */
    val Delete: ImageVector by lazy {
        line("app_delete", "M12,4 a8,8 0 1,0 0,16 a8,8 0 1,0 0,-16 M8,12 h8")
    }

    /** 上移。 */
    val MoveUp: ImageVector by lazy { line("app_move_up", "M6,14 L12,8 L18,14") }

    /** 下移。 */
    val MoveDown: ImageVector by lazy { line("app_move_down", "M6,10 L12,16 L18,10") }

    /** 重命名（铅笔）。 */
    val Rename: ImageVector by lazy {
        line("app_rename", "M4,20 h4 L19,9 a2.8,2.8 0 0 0 -4,-4 L4,16 z M13.5,6.5 l4,4")
    }

    /** 装饰图标（四角星 + 圆点），无实际语义，仅用于点缀。 */
    val Sparkle: ImageVector by lazy {
        line(
            "app_sparkle",
            "M11,3 C11.6,8.2 12.8,9.4 18,10 C12.8,10.6 11.6,11.8 11,17 C10.4,11.8 9.2,10.6 4,10 C9.2,9.4 10.4,8.2 11,3 Z",
            "M18,15.5 a2.5,2.5 0 1,0 0.1,0",
        )
    }

    /** 装饰图标（水滴），无实际语义，用于颜色相关入口。 */
    val Droplet: ImageVector by lazy {
        line(
            "app_droplet",
            "M12,3 C12,3 6,9.8 6,14 a6,6 0 0 0 12,0 C18,9.8 12,3 12,3 z",
        )
    }

    /** 浅色模式（太阳）。 */
    val LightMode: ImageVector by lazy {
        line(
            "app_light_mode",
            "M12,8 a4,4 0 1,0 0,8 a4,4 0 1,0 0,-8",
            "M12,2 v2 M12,20 v2 M2,12 h2 M20,12 h2 " +
                "M4.9,4.9 l1.4,1.4 M17.7,17.7 l1.4,1.4 " +
                "M19.1,4.9 l-1.4,1.4 M6.3,17.7 l-1.4,1.4",
        )
    }

    /** 深色模式（月亮）。 */
    val DarkMode: ImageVector by lazy {
        line("app_dark_mode", "M20,14.5 A8.5,8.5 0 0 1 9.5,4 a8.5,8.5 0 1,0 10.5,10.5 z")
    }

    /** 跟随系统（对比圆：描边圆 + 右半填充）。 */
    val AutoMode: ImageVector by lazy {
        ImageVector.Builder(
            name = "app_auto_mode",
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f,
        ).apply {
            addPath(
                pathData = addPathNodes("M12,3 a9,9 0 1,0 0,18 a9,9 0 1,0 0,-18"),
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            )
            addPath(
                pathData = addPathNodes("M12,3 a9,9 0 0 1 0,18 z"),
                fill = SolidColor(Color.Black),
            )
        }.build()
    }

    /** 备份进度（导出）。 */
    val BackupProgress: ImageVector by lazy {
        line("app_backup", "M12,15 V4 M8,8 L12,4 L16,8 M5,13 v6 h14 v-6")
    }

    /** 导入备份。 */
    val ImportBackup: ImageVector by lazy {
        line("app_import", "M12,4 v11 M8,11 L12,15 L16,11 M5,13 v6 h14 v-6")
    }

    /** 删除词典（书 + 叉号；危险操作使用警示色）。 */
    val DeleteDictionary: ImageVector by lazy {
        line(
            "app_delete_dictionary",
            "M5,4 h11 a1,1 0 0 1 1,1 v14 a1,1 0 0 1 -1,1 h-11 z M8,4 v16 M8,9 h5 M8,13 h5",
            "M15.5,14.5 l4.5,4.5 M20,14.5 l-4.5,4.5",
        )
    }

    /** 全局发音库（扬声器 + 托盘）。 */
    val AudioLibrary: ImageVector by lazy {
        line(
            "app_audio_library",
            "M4,18 h16 M4,18 v-3 M20,18 v-3",
            "M7,8 h3 l4,-3 v10 l-4,-3 h-3 z",
            "M16.5,8.5 a4.5,4.5 0 0 1 0,7",
        )
    }

    /** 清除全局发音库：同心圆，纯几何造型，简约安静。 */
    val ClearAudioLibrary: ImageVector by lazy {
        line(
            "app_clear_audio_library",
            "M12,4 a8,8 0 1 0 0,16 a8,8 0 1 0 0,-16",
            "M12,8 a4,4 0 1 0 0,8 a4,4 0 1 0 0,-8",
        )
    }

    /** 外观设置（调色板）。 */
    val Appearance: ImageVector by lazy {
        line(
            "app_appearance",
            "M12,3 a9,9 0 1,0 0,18 c1.6,0 2.2,-1.1 2.2,-2.2 c0,-1.4 -1.1,-2 -1.1,-3.4 c0,-1.5 1.1,-2.4 2.6,-2.4 h1.8 c2,0 3.5,-1.6 3.5,-3.5 c0,-3.8 -4,-6.5 -9,-6.5 z",
            "M7,11.2 a0.7,0.7 0 1,0 1.4,0 a0.7,0.7 0 1,0 -1.4,0",
            "M9.3,7.2 a0.7,0.7 0 1,0 1.4,0 a0.7,0.7 0 1,0 -1.4,0",
            "M13.6,6.8 a0.7,0.7 0 1,0 1.4,0 a0.7,0.7 0 1,0 -1.4,0",
        )
    }

    /** 智能筛选器（漏斗）。 */
    val Filter: ImageVector by lazy { line("app_filter", "M4,5 h16 l-6,7 v6 l-4,2 v-8 z") }

    /** 振动反馈（手机 + 振动波）。 */
    val Vibration: ImageVector by lazy {
        line(
            "app_vibration",
            "M9,5 h6 a1,1 0 0 1 1,1 v12 a1,1 0 0 1 -1,1 h-6 a1,1 0 0 1 -1,-1 v-12 a1,1 0 0 1 1,-1 z",
            "M5,9 v6 M19,9 v6 M3,10.5 v3 M21,10.5 v3",
        )
    }

    /** 滑动音效（音符）。 */
    val SwipeSound: ImageVector by lazy {
        line(
            "app_swipe_sound",
            "M9,17 V6 l8,-1 v11",
            "M7,17 a2,2 0 1,0 4,0 a2,2 0 1,0 -4,0",
            "M15,16 a2,2 0 1,0 4,0 a2,2 0 1,0 -4,0",
        )
    }

    /** 自动发音（扬声器 + 两道声波）。 */
    val AutoPronounce: ImageVector by lazy {
        line(
            "app_auto_pronounce",
            "M4,10 v4 h3 l4,3.5 v-11 l-4,3.5 z",
            "M14.5,9.5 a3.5,3.5 0 0 1 0,5",
            "M17.2,7.3 a7,7 0 0 1 0,9.4",
        )
    }

    /** 再学一些（加号）。 */
    val StudyMore: ImageVector by lazy {
        line("app_study_more", "M12,4 a8,8 0 1,0 0,16 a8,8 0 1,0 0,-16 M12,8 v8 M8,12 h8")
    }

    /** 今日内容复习（循环箭头 + 勾）。 */
    val ReviewToday: ImageVector by lazy {
        line("app_review_today", "M19,12 a7,7 0 1,1 -2.2,-5.1 M19,4 v4 h-4 M9,12.5 l2,2 l4,-4")
    }

    /** 认识（勾）。 */
    val Known: ImageVector by lazy { line("app_known", "M5,12.5 L10,17 L19,7") }

    /** 很熟悉（星）。 */
    val VeryFamiliar: ImageVector by lazy {
        line(
            "app_very_familiar",
            "M12,3.5 l2.6,5.3 5.9,0.9 -4.3,4.1 1,5.9 -5.2,-2.8 -5.2,2.8 1,-5.9 -4.3,-4.1 5.9,-0.9 z",
        )
    }

    /** 撤回（左弯箭头）。 */
    val Undo: ImageVector by lazy { line("app_undo", "M9,14 L4,9 L9,4 M4,9 h9 a6,6 0 0 1 0,12 h-3") }

    /** 背屏学习模式（锁屏）。 */
    val LockScreen: ImageVector by lazy {
        line(
            "app_lock_screen",
            "M6,11 h12 a1,1 0 0 1 1,1 v7 a1,1 0 0 1 -1,1 h-12 a1,1 0 0 1 -1,-1 v-7 a1,1 0 0 1 1,-1 z",
            "M8,11 v-3 a4,4 0 0 1 8,0 v3",
        )
    }

    /** 系统 TTS（对话气泡 + 文字线）。 */
    val Tts: ImageVector by lazy {
        line(
            "app_tts",
            "M4,5 h16 a1,1 0 0 1 1,1 v10 a1,1 0 0 1 -1,1 h-9 l-5,4 v-4 h-2 a1,1 0 0 1 -1,-1 v-10 a1,1 0 0 1 1,-1 z",
            "M8,9 h8 M8,13 h5",
        )
    }

    /** 中英文顺序。 */
    val SpeechOrder: ImageVector by lazy {
        line("app_speech_order", "M6,16 L3,19 L6,22 M3,19 h14 M18,8 L21,5 L18,2 M21,5 h-14")
    }

    // ------------------------------------------------------- 底部 Tab（14.7）

    /** 查词：放大镜叠加小词条/书页（线性）。 */
    val TabSearch: ImageVector by lazy { Search }

    /** 查词（填充）。 */
    val TabSearchFilled: ImageVector by lazy {
        filled("app_tab_search_filled", "M5,4 h8 l4,4 v12 h-12 z M13,4 v4 h4", "M9.5,13 a2.8,2.8 0 1,0 5.6,0 a2.8,2.8 0 1,0 -5.6,0 M13.5,15.5 l3.2,3.2")
    }

    /** 学习：打开的书本，书页上有一张卡片（线性）。 */
    val TabStudy: ImageVector by lazy {
        line(
            "app_tab_study",
            "M3,6 c3,-1.5 6,-1.5 9,0 c3,-1.5 6,-1.5 9,0 v13 c-3,-1.5 -6,-1.5 -9,0 c-3,-1.5 -6,-1.5 -9,0 z M12,6 v13",
            "M6.5,9.5 h3.5 v4 h-3.5 z",
        )
    }

    /** 学习（填充）。 */
    val TabStudyFilled: ImageVector by lazy {
        filled(
            "app_tab_study_filled",
            "M3,6 c3,-1.5 6,-1.5 9,0 c3,-1.5 6,-1.5 9,0 v13 c-3,-1.5 -6,-1.5 -9,0 c-3,-1.5 -6,-1.5 -9,0 z",
            "M6.5,9.5 h3.5 v4 h-3.5 z",
        )
    }

    /** 词典：三本竖立/叠放的书，最前一本有书签（线性）。 */
    val TabDictionary: ImageVector by lazy {
        line(
            "app_tab_dictionary",
            "M4,4 h4 v16 h-4 z M8,4 h4 v16 h-4 z M12,4 h8 v16 h-8 z",
            "M17,4 v5 l1.5,-1.5 l1.5,1.5 v-5",
        )
    }

    /** 词典（填充）。 */
    val TabDictionaryFilled: ImageVector by lazy {
        filled(
            "app_tab_dictionary_filled",
            "M4,4 h4 v16 h-4 z",
            "M8,4 h4 v16 h-4 z",
            "M12,4 h8 v16 h-8 z",
            "M17,4 v5 l1.5,-1.5 l1.5,1.5 v-5",
        )
    }

    // ------------------------------------------------------ 学习快捷按钮（14.8）

    /** 交换：上下两个圆角矩形，中间双向箭头。 */
    val Exchange: ImageVector by lazy {
        line(
            "app_quick_exchange",
            "M7,3 h10 a1,1 0 0 1 1,1 v4 a1,1 0 0 1 -1,1 h-10 a1,1 0 0 1 -1,-1 v-4 a1,1 0 0 1 1,-1 z",
            "M7,15 h10 a1,1 0 0 1 1,1 v4 a1,1 0 0 1 -1,1 h-10 a1,1 0 0 1 -1,-1 v-4 a1,1 0 0 1 1,-1 z",
            "M8,12 h8 M9.5,10.5 L8,12 L9.5,13.5 M14.5,10.5 L16,12 L14.5,13.5",
        )
    }

    /** 发音：喇叭 + 两道声波（线性）。 */
    val Pronounce: ImageVector by lazy {
        line(
            "app_quick_pronounce",
            "M3.5,9.5 v5 h3.5 l4.5,3.8 v-12.6 l-4.5,3.8 z",
            "M14.5,9.5 a3.5,3.5 0 0 1 0,5",
            "M17.2,7.3 a7,7 0 0 1 0,9.4",
        )
    }

    /** 发音：播放中填充并显示声波。 */
    val PronouncePlaying: ImageVector by lazy {
        filled(
            "app_quick_pronounce_playing",
            "M3.5,9.5 v5 h3.5 l4.5,3.8 v-12.6 l-4.5,3.8 z",
            "M14.5,9.5 a3.5,3.5 0 0 1 0,5 a3.5,3.5 0 0 1 0,-5 z",
            "M17.2,7.3 a7,7 0 0 1 0,9.4 a7,7 0 0 1 0,-9.4 z",
        )
    }

    /** 快速学习开：闪电 + 向右播放三角，开启时填充。 */
    val QuickLearnOn: ImageVector by lazy {
        filled(
            "app_quick_learn_on",
            "M11,2 L5,13 h5 l-1,9 l6,-11 h-5 l1,-9 z",
            "M16,9 l4.5,3 l-4.5,3 z",
        )
    }

    /** 快速学习关：闪电 + 暂停双竖线，线性低强调。 */
    val QuickLearnOff: ImageVector by lazy {
        line(
            "app_quick_learn_off",
            "M11,2 L5,13 h5 l-1,9 l6,-11 h-5 l1,-9 z",
            "M16.5,9 v6 M19.5,9 v6",
        )
    }

    /** 不认识：词卡 + 圆形叉号（触发时以警示色填充显示）。 */
    val Unknown: ImageVector by lazy {
        line(
            "app_quick_unknown",
            "M4,5 h11 a1,1 0 0 1 1,1 v12 a1,1 0 0 1 -1,1 h-11 a1,1 0 0 1 -1,-1 v-12 a1,1 0 0 1 1,-1 z",
            "M7,9 h6 M7,12 h4",
            "M17.5,13.5 a4,4 0 1,0 0,8 a4,4 0 1,0 0,-8",
            "M15.8,15.8 l3.4,3.4 M19.2,15.8 l-3.4,3.4",
        )
    }

    /** 不认识（填充，触发时警示色）。 */
    val UnknownFilled: ImageVector by lazy {
        filled(
            "app_quick_unknown_filled",
            "M4,5 h11 a1,1 0 0 1 1,1 v12 a1,1 0 0 1 -1,1 h-11 a1,1 0 0 1 -1,-1 v-12 a1,1 0 0 1 1,-1 z",
            "M17.5,13.5 a4,4 0 1,0 0,8 a4,4 0 1,0 0,-8",
        )
    }

    // ------------------------------------------------------------------ 内部

    /** 线性图标：2dp 线宽、圆角端点与圆角连接（需求 14.6）。 */
    private fun line(name: String, vararg paths: String): ImageVector = build(name, paths, filled = false)

    /** 填充图标：选中/激活状态。 */
    private fun filled(name: String, vararg paths: String): ImageVector = build(name, paths, filled = true)

    private fun build(name: String, paths: Array<out String>, filled: Boolean): ImageVector {
        val builder = ImageVector.Builder(
            name = name,
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f,
        )
        paths.forEach { path ->
            val nodes = addPathNodes(path)
            if (filled) {
                builder.addPath(pathData = nodes, fill = SolidColor(Color.Black))
            } else {
                builder.addPath(
                    pathData = nodes,
                    stroke = SolidColor(Color.Black),
                    strokeLineWidth = 2f,
                    strokeLineCap = StrokeCap.Round,
                    strokeLineJoin = StrokeJoin.Round,
                )
            }
        }
        return builder.build()
    }
}
