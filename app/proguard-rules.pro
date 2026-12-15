# 第 12 层：release 混淆规则（保持行为，仅裁剪未用代码以控制体积）。

# 保留注解、泛型与内部类信息（Room / 协程 / 反射读取需要）。
-keepattributes *Annotation*, Signature, InnerClasses, EnclosingMethod

# Room 实体与 DAO 投影：字段名即列名，不能被混淆。
-keep class worlwindow.app.data.local.entity.** { *; }
-keep class worlwindow.app.data.local.dao.** { *; }

# 备份/设置等以名称序列化的枚举（引擎状态、学习模式、按钮顺序）。
-keepclassmembers enum worlwindow.app.** { *; }

# LZO 解压库（Apache-2.0）在 JVM 单元测试/可选依赖上的引用。
-dontwarn org.anarres.lzo.**
-dontwarn javax.**
-dontwarn org.slf4j.**

# Android 框架组件由清单引用，默认规则已保留；此处显式保留 Service。
-keep class worlwindow.app.service.BackScreenStudyService { *; }
