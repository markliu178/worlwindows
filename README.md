# 世界之窗（WorlWindows）

完全离线的 Android 单词卡片学习软件。需求文档见 `app.txt`（仓库外），本仓库为分层实现。

- 应用名：世界之窗
- 平台：Android 9（API 28）及以上
- 技术栈：Kotlin + Jetpack Compose（Material 3）+ Room
- 许可证：GPL-3.0（见 `LICENSE`）

## 当前进度

**第 1 层：工程框架（已完成）**

本层只搭建可扩展骨架，不实现业务行为：

- Gradle 工程、Compose 主题、三 Tab 导航与占位页面
- Room 数据库实体 / DAO / 仓库骨架
- MDX/MDD 解析、学习引擎、备份层的接口与占位实现
- 分层开发清单：[docs/开发分层与任务清单.txt](docs/开发分层与任务清单.txt)

后续层按清单逐个任务推进，每个任务只做一层。

## 构建

- JDK 17
- Android SDK 34
- Android Studio Ladybug 或更新版本

```bash
./gradlew :app:assembleDebug
```

> 已在 JDK 17 + Android SDK 34 下通过 `:app:assembleDebug`（debug APK 约 24MB）。
> 已校验 APK 权限：仅存储（maxSdk 29）与振动，无 INTERNET。尚未在真机/模拟器做交互验证。

## 目录

```
app/src/main/java/worlwindow/app/
├── data/       数据层：Room 实体、DAO、仓库
├── parser/     解析层：MDX/MDD 接口与导入骨架
├── engine/     学习引擎：队列、熟悉度、复习、会话
├── backup/     备份层：HTML 内嵌 JSON
├── ui/         UI 层：主题、导航、页面
└── util/       常量与工具
```

## 说明

- 需求原文 Application ID 为 `worlwindow`；Android 要求至少两段，暂用 `worlwindow.app`，待确认后统一修改。
- 普通模式不申请 INTERNET 权限，不集成任何联网 SDK。
