# 世界之窗（WorlWindows）

完全离线的 Android 单词卡片学习软件。需求文档见 `app.txt`（仓库外），本仓库为分层实现。

- 应用名：世界之窗
- 平台：Android 9（API 28）及以上
- 技术栈：Kotlin + Jetpack Compose（Material 3）+ Room
- 许可证：GPL-3.0（见 `LICENSE`）

## 当前进度

全部 12 层已实现（第 1–12 层，2026-12-15）：

- 第 1 层 工程框架（Gradle/主题/导航/Room/接口骨架）
- 第 2 层 数据与设置基础设施（SAF、类型化设置、依赖装配）
- 第 3 层 MDX/MDD 解析与词典导入（文件夹式识别）
- 第 4 层 查词、搜索历史与详情页
- 第 5 层 学习队列、智能筛选与每日目标
- 第 6 层 熟悉度、复习计划、撤回与快速学习核心
- 第 7 层 学习卡片竖屏 UI、手势与快捷按钮
- 第 8 层 横屏四栏布局与按钮顺序自定义
- 第 9 层 发音、音效与振动
- 第 10 层 背屏学习模式（前台服务、系统 TTS、音量键）
- 第 11 层 备份与合并导入（HTML 内嵌 JSON）
- 第 12 层 外观、图标、性能与验收记录

学习算法重构（2026-12-20）：保留熟悉度评价体系，长期排期改为 SM-2
（EF + 间隔 + 到期日 + 错误数）；熟悉度通过“保底间隔 / 增长倍率 / 复习排序”
参与算法。新增每日复习上限、新旧词混合方式、间隔抖动与学习设置；
数据库升级到 v11 并按“全部重置”清空旧学习进度，v12 记录卡片口径进度。

## 学习与复习逻辑

- **评价**：认识 / 不认识 / 很熟悉（快速学习等同认识）；熟悉度规则决定当日重现次数
  与重现卡位次。
- **长期排期（SM-2 改进）**：每个单词维护 EF、间隔、到期日与遗忘次数。
  成功复习时 `新间隔 = 旧间隔 × EF × 熟悉度增长倍率`；不认识时间隔重置为 1 天并降低 EF；
  间隔限制在 1–366 天并带 ±5% 抖动。
- **熟悉度与算法的融合**：熟悉度阶梯作为间隔下限（可开关），同时参与增长倍率与
  复习队列排序（同到期日时越不熟越先复习）。
- **队列**：到期复习优先（到期日 → 熟悉度 → 错误数 → 随机），新词按词典顺序或随机；
  支持每日复习上限与新词/复习混合顺序。
- **当日重现**：重现卡均匀铺开在剩余队列中，同一单词至少间隔 3 张卡，不熟词整体前移。
- **掌握度**：按间隔分桶展示（新 / 学习 / 巩固 / 熟练 / 已掌握）。

学习与复习的设计参考了下列项目与产品，详见“鸣谢”。

## 鸣谢

本应用的开发与学习复习逻辑参考了以下项目与产品（按先后顺序）：

1. [词悦]项目地址：https://github.com/mumu-lhl/Ciyue
2. [English_srs](https://github.com/xy1105/English_srs)（SM-2 间隔重复实现）
3. [MDict](https://www.mdict.cn/)（MDX/MDD 词典格式）
4. [OpenCode](https://opencode.ai/)（AI 协作开发工具）
5. SubQ（SubQ Savant 1.4 模型的开发公司）
6. [欧路词典](https://www.eudic.net/)（学习设置与复习顺序设计）

其中 English_srs 的 SM-2 排期思路、欧路词典的学习设置（新词顺序、复习顺序、
卡片重现）启发了本应用的学习与复习逻辑；MDict 定义了本应用解析词典所依赖的
MDX/MDD 格式；OpenCode 项目与 SubQ Savant 1.4 模型参与了本应用的开发与代码整理。

分层清单：[docs/开发分层与任务清单.txt](docs/开发分层与任务清单.txt)；验收对照：[docs/验收记录.md](docs/验收记录.md)。

## 构建

- JDK 17
- Android SDK 34
- Android Studio Ladybug 或更新版本

```bash
./gradlew :app:assembleDebug        # 调试包
./gradlew :app:assembleRelease      # 正式包（已启用混淆与资源裁剪）
./gradlew :app:testDebugUnitTest    # 单元测试
```

> 正式包签名：CI 从仓库 Secrets（`SIGNING_KEY` / `KEY_ALIAS` / `KEY_PASSWORD`）读取；
> 本地可复制 `keystore.properties.example` 为 `keystore.properties`（已 gitignore）后填写。
> 签名文件与密码绝不进入仓库。

> 已校验 APK 权限：普通模式仅存储（maxSdk 29）与振动；背屏学习模式额外使用通知、
> 前台服务（specialUse）、唤醒锁与锁屏相关权限；无 INTERNET。真机交互验证见 `docs/验收记录.md`。

## 目录

```
app/src/main/java/worlwindow/app/
├── data/       数据层：Room 实体、DAO、仓库、设置、SAF
├── parser/     解析层：MDX/MDD 解析、同名配对、多卷合并、文件夹扫描
├── engine/     学习引擎：队列、熟悉度、复习、会话、快速学习
├── backup/     备份层：HTML 内嵌 JSON 导出与合并导入
├── audio/      发音与音效：MDD 音频、滑动音效、背屏中文 TTS
├── service/    背屏学习前台服务
├── system/     锁屏监听、音量键处理
├── ui/         UI 层：主题、背景、图标、导航、页面
└── util/       常量与工具
```

## 说明

- 需求原文 Application ID 为 `worlwindow`；Android 要求至少两段，暂用 `worlwindow.app`，待确认后统一修改。
- 普通模式不申请 INTERNET 权限，不集成任何联网 SDK。
