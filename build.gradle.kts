// 世界之窗（WorlWindows）根构建脚本
// 第 1 层：仅提供可扩展的工程框架，具体功能分层见 docs/开发分层与任务清单.txt

plugins {
    id("com.android.application") version "8.5.2" apply false
    id("org.jetbrains.kotlin.android") version "1.9.24" apply false
    id("com.google.devtools.ksp") version "1.9.24-1.0.20" apply false
}
