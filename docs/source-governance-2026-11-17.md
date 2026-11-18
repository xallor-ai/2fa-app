# 历史治理源码检查点（2026-11-17 / 材料所有权）

本文件只描述11-17归档，不表示当前交付。最新归档入口见[source-handoff-2026-11-18.md](source-handoff-2026-11-18.md)。

本检查点的产品源码基线为896de5b（Import/Backup材料、任务启动前取消、reader/协议/文件锁治理均已包含），最终文档提交及逐文件SHA以外部归档清单为准。它不是整个治理Goal完成声明，也不覆盖后续后台同步/测试工具重构。

自动同步与账号测试资源治理继续推进到 `903a892`：be4334b 的内部fixture/hash传输、四轮独立API30账号验收及其证据已写入文档；d65f3d0补BackendFixture receipt与错误分层，39171a7将并发和双设备 phase 接入OwnedEmulator/共享Device传输与reverse，903a892将同步强杀后端接入BackendFixture；独立离线工具测试通过，真实双AVD顺序矩阵通过，崩溃恢复矩阵仍未完成。

- 归档：`evidence/local/source/xallor-source-2026-11-17-governance-ownership.zip`。
- 清单：同名 `.json`，记录sourceCommit、逐包摘要、文件数及 `wholeGoalComplete=false`；ZIP内SOURCE-PACKAGE.json列出逐文件SHA。
- 生成入口：`python scripts/package-source.py --output evidence/local/source/xallor-source-2026-11-17-governance-ownership.zip`，使用新文件名、独占创建，不覆盖11-16包。
- 验证日志：`evidence/local/governance-2026-11-17/`；独立JVM与Android运行各自绑定日志、XML/receipt及APK哈希。源码归档本身不证明构建或设备通过。

Debug product SHA为 `ec2d7a90f319358cea36875cef41993a225fabfbc865a7b16ec821f2c986d49d`，androidTest SHA为 `3c097a96a14294c310bb5fe57c5d05d826e6d286d6c42dfdc4d0bcc7dfe40782`。这是本机工具/缓存构建，不是新机器、正式签名、真机、公网或远端CI证明。最新状态和仍未完成项见[current-state.md](current-state.md)。
