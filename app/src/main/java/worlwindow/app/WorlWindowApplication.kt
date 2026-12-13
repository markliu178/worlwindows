package worlwindow.app

import android.app.Application

/**
 * 应用入口。
 *
 * 第 1 层只持有全局 Context；依赖装配（数据库、仓库、解析器）在各层按需补充。
 */
class WorlWindowApplication : Application()
