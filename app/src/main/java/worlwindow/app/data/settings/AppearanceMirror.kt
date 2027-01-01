package worlwindow.app.data.settings

import android.content.Context
import android.content.SharedPreferences

/**
 * 外观设置镜像：把当前生效的外观（底色 / 图片背景 / 遮罩 / 夜间模式）同步缓存在
 * SharedPreferences 中，供冷启动首帧在 Room 尚未打开前直接读取。
 *
 * - 写入方：SettingsRepository 的外观写入入口与设置解码（用于旧版本数据迁移）。
 * - 读取方：MainActivity 在 setContent 前同步读取一次，作为 Compose 初始外观，
 *   这样首帧就是用户真实底色，不会先闪默认浅色/深色再切换。
 * - 只存 5 个外观字段，文件很小；全部只在内存修改 + 异步落盘（apply），不阻塞主线程。
 */
class AppearanceMirror(context: Context) {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    /** 同步读取镜像；尚未写入过时返回默认外观。 */
    @Synchronized
    fun read(): AppearanceSettings = AppearanceSettings(
        baseColorLightArgb = if (prefs.contains(KEY_BASE_LIGHT)) prefs.getInt(KEY_BASE_LIGHT, 0) else null,
        baseColorDarkArgb = if (prefs.contains(KEY_BASE_DARK)) prefs.getInt(KEY_BASE_DARK, 0) else null,
        backgroundImageUri = prefs.getString(KEY_BACKGROUND_URI, null)?.takeIf { it.isNotBlank() },
        maskOpacityPercent = prefs.getInt(KEY_MASK_OPACITY, AppearanceSettings.DEFAULT_MASK_OPACITY_PERCENT)
            .coerceIn(
                AppearanceSettings.MIN_MASK_OPACITY_PERCENT,
                AppearanceSettings.MAX_MASK_OPACITY_PERCENT,
            ),
        darkMode = DarkMode.fromStorage(prefs.getString(KEY_DARK_MODE, null)),
    )

    /** 镜像是否已经写入过（旧版本升级上来第一次启动时为 false）。 */
    @Synchronized
    fun isInitialized(): Boolean = prefs.contains(KEY_INITIALIZED)

    /** 覆盖写入完整外观；内容未变化时不写。 */
    @Synchronized
    fun write(appearance: AppearanceSettings) {
        if (read() == appearance) return
        val editor = prefs.edit()
        editor.putNullableInt(KEY_BASE_LIGHT, appearance.baseColorLightArgb)
        editor.putNullableInt(KEY_BASE_DARK, appearance.baseColorDarkArgb)
        val uri = appearance.backgroundImageUri?.takeIf { it.isNotBlank() }
        if (uri == null) editor.remove(KEY_BACKGROUND_URI) else editor.putString(KEY_BACKGROUND_URI, uri)
        editor.putInt(KEY_MASK_OPACITY, appearance.maskOpacityPercent)
        editor.putString(KEY_DARK_MODE, appearance.darkMode.name)
        editor.putBoolean(KEY_INITIALIZED, true)
        // apply：内存值立即生效，磁盘落盘异步完成，不阻塞主线程。
        editor.apply()
    }

    /** 基于当前镜像修改单个字段（外观写入入口使用）。 */
    @Synchronized
    fun update(transform: (AppearanceSettings) -> AppearanceSettings) {
        write(transform(read()))
    }

    private companion object {
        const val PREFS_NAME = "appearance_mirror"
        const val KEY_BASE_LIGHT = "base_light"
        const val KEY_BASE_DARK = "base_dark"
        const val KEY_BACKGROUND_URI = "background_uri"
        const val KEY_MASK_OPACITY = "mask_opacity"
        const val KEY_DARK_MODE = "dark_mode"
        const val KEY_INITIALIZED = "initialized"
    }
}

private fun SharedPreferences.Editor.putNullableInt(key: String, value: Int?) {
    if (value == null) remove(key) else putInt(key, value)
}
