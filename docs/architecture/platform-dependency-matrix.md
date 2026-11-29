# 模块平台依赖矩阵（审查表）

更新：2026-11-29。  
状态：**审查脚手架**。结论列在证据齐备前保持「待审查」；**禁止先填结论再找证据**。

用途：回答「现有 Kotlin 核心里，哪些可共享源码、哪些需抽象、哪些只能靠协议与 Golden Vectors 对齐」。对应跨平台原则见 [cross-platform-architecture](cross-platform-architecture.md)。

本表**不**改写生产依赖图。实际 `project(...)` 边以 [architecture.md](../architecture.md) 与 `scripts/check-repository.py` 的 `EDGES` 为准。表中「层次 / 目标共享方式」是**意图分类**，不是已验证的可移植性结论，也不是新的 Gradle 约束。

## 填写规则

- **Android / JVM 专属依赖**：观察事实（build / import / 副作用）；未知写 **待审查**。
- **目标共享方式**：意图，不是「已可移植」。
- **已验证可移植性**：仅 Phase 2+ 证据；否则 **待审查**。勿用意图冒充结论。
- Phase 1 可记已知 build 事实；本表不是完整可移植性审计。

Phase 2 优先核：`core:otp`、`core:model`、account-key 相关 `core:crypto` 切片；暂不改 `account`/`sync` 生产实现。检查项：Gradle 生产依赖、源码 import、FS/线程/时钟/网络副作用、JVM-only 测试假定、非 JVM 等价库。

目标共享方式枚举：共享源码（待证）· 优先共享源码 · 先审查再决定 · KMP 或跨语言一致性 · 平台客户端 · 产品契约（语义）+ JVM 落点 · 服务端边界。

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
| `protocol` | 产品契约的 JVM 落点 | 无 | Kotlin/JVM（`java-library`，见 `protocol/build.gradle.kts`） | 产品契约（语义）+ JVM 落点 | 待审查 | DTO/限额/JS 安全整数；当前非语言无关源码包；他运行时复用方式另评 |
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
