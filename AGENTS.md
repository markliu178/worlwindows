# AGENTS.md

- 功能说明与需求以 `README.md` 和当前代码为准；`docs/` 下的历史文档仅作参考。
- 卡片学习目前只适配 Cambridge English-Chinese (Simplified) Dictionary，适配其它词典的方法见 `README.md`。
- 签名信息只通过环境变量或本地 `keystore.properties`（已 gitignore）读取，绝不提交；模板见 `keystore.properties.example`。
- 运行 Gradle 验证时使用 `--no-daemon`，不要在后台留下常驻编译进程。
