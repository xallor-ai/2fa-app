# 模块平台依赖矩阵（审查表）

更新：2026-11-29。  
状态：**审查脚手架**。结论列在证据齐备前保持「待审查」；**禁止先填结论再找证据**。

用途：回答「现有 Kotlin 核心里，哪些可共享源码、哪些需抽象、哪些只能靠协议与 Golden Vectors 对齐」。对应跨平台原则见 [cross-platform-architecture](cross-platform-architecture.md)。

本表**不**改写生产依赖图。实际 `project(...)` 边以 [architecture.md](../architecture.md) 与 `scripts/check-repository.py` 的 `EDGES` 为准。表中「层次 / 目标共享方式」是**意图分类**，不是已验证的可移植性结论，也不是新的 Gradle 约束。

## 三列证据含义（填写时分开写）

| 列含义 | 写什么 | 不写什么 |
|--------|--------|----------|
| 观察到的依赖 | 已在 build 文件 / 源码 import / 副作用中看到的事实 | 希望将来怎样 |
| 目标共享方式 | 架构意图（本表枚举） | 「已经可移植」 |
| 已验证可移植性 | Phase 2+ 跑过的证据链接；未知则保持 **待审查** | 用意图冒充结论 |

Phase 1 可引用现有 build/源码事实作备注，但**不**把本脚手架做成完整可移植性审计。

## 审查方法（后续 Phase 2）

对每个模块实际检查：

1. Gradle 生产依赖（含传递意图：密码学、序列化、协程、OkHttp 等）
2. 源码 `import`（`java.*` / `javax.*` / `android.*` / 第三方）
3. 文件系统、线程、时钟、网络副作用
4. 测试是否绑定 JVM-only 假定
5. 第三方库是否具备 KMP / 非 JVM 等价实现

最小验证优先：`core:otp`、`core:model`、与 account-key 向量直接相关的 `core:crypto` 切片。  
**暂不**为评估去改 `core:account` / `core:sync` 生产实现。

## 目标共享方式（枚举）

| 标签 | 含义 |
|------|------|
| 共享源码（待证） | 希望进入可移植公共源码（如 KMP commonMain）；需证据 |
| 优先共享源码 | 解析/纯函数倾向；仍需审查 |
| 先审查再决定 | 可能混合领域语义与平台 I/O |
| KMP 或跨语言一致性 | 密码学尤其需要向量兜底 |
| 平台客户端 | UI / 系统能力，不作为跨语言 core |
| 产品契约（语义）+ JVM 落点 | 语言无关产品/wire 契约；仓库内 `protocol` 模块是当前 JVM 实现，其他运行时不默认消费该库 |
| 服务端边界 | 不并入客户端共享核心 |

## 矩阵

| 模块 | 层次（意图） | Android 依赖 | JVM 专属依赖 | 目标共享方式 | 已验证可移植性 | 证据 / 备注（观察） |
|------|--------------|--------------|--------------|--------------|----------------|---------------------|
| `core:model` | Domain 语义 | 待审查 | 待审查 | 共享源码（待证） | 待审查 | 架构述无网络；密钥容器关闭语义需核 |
| `core:otp` | Domain 语义 | 待审查 | 待审查 | 共享源码（待证） | 待审查 | 无 UI/持久化；时钟由调用方传入（架构已述）；RFC 向量见 `TotpTest.kt` |
| `core:import` | Import 语义 | 待审查 | 待审查 | 优先共享源码 | 待审查 | 解析 vs 扫码应分离；Protobuf 依赖待核 |
| `core:crypto` | Security 语义 | 待审查 | 待审查 | KMP 或跨语言一致性 | 待审查 | JCE/BC 等需核；对齐 [account-key-protocol](../account-key-protocol.md) |
| `core:account` | Security 语义 | 待审查 | 待审查 | 先审查再决定 | 待审查 | 无 HTTP；密钥协议应平台无关 |
| `core:sync` | Sync 语义 + 协调/I/O 可能混合 | 待审查 | 待审查 | 先审查再决定 | 待审查 | 不依赖 HTTP 实现；文件/线程是否渗入待核 |
| `core:vault` | Storage 边界（Domain vs Storage） | 待审查 | 待审查 | 先审查再决定 | 待审查 | 含持久化职责；文件锁/nio 待核 |
| `core:backup` | Storage 边界 | 待审查 | 待审查 | 先审查再决定 | 待审查 | 依赖 vault；预览门禁属领域 |
| `core:account-client` | Client infrastructure | 待审查 | 待审查 | 先审查再决定 | 待审查 | **含 HTTP**；Transport 与平台网络；含 CloudVaultReader |
| `protocol` | 产品契约的 JVM 落点 | 待审查 | 待审查（`java-library` + Kotlin JVM） | 产品契约（语义）+ JVM 落点 | 待审查 | DTO/限额/JS 安全整数；**非**语言无关源码包 |
| `extension:profile` | Extension | 待审查 | 待审查 | 先审查再决定 | 待审查 | 非首版跨平台阻塞项 |
| `extension:profile-storage` | Extension | 待审查 | 待审查 | 先审查再决定 | 待审查 | 含宿主生命周期 |
| `provider:github` | Extension | 待审查 | 待审查 | 先审查再决定 | 待审查 | 网络边界固定 |
| `server` | Server | 待审查 | 待审查 | 服务端边界 | 待审查 | 生产图不加载客户端明文模型 |
| `app` | Platform | 适用 | N/A | 平台客户端 | N/A（平台实现） | Keystore/相机/SAF/UI |
| `device-tests` | Platform tests | 适用 | N/A | 平台客户端 | N/A | 非生产依赖图 |

填写「证据 / 备注」时链接到具体源文件、依赖坐标或审查笔记；空口结论无效。

## 与目录策略

- **不**因本表去搬迁 `app/` 或新建空 `clients/`。
- Harmony / Web 工程仅在对应 Phase 启动时进入仓库；归属可为未来的 `clients/<platform>`。
