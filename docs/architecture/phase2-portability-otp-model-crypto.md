# Phase 2：`otp` / `model` / `crypto` 最小可移植性评估

更新：2026-11-29。  
状态：**评估完成（文档证据）**；不表示 KMP、非 JVM 共享源码或 Harmony 已实现。矩阵见 [platform-dependency-matrix](platform-dependency-matrix.md)。对应 Issue #3。

范围仅三模块生产源码与既有单测入口。不改 Gradle 图、不上 KMP、不迁向量、不做客户端。

## 方法

对每个模块核对：`build.gradle.kts` 生产依赖、`src/main` import、FS/线程/时钟/网络副作用、测试假定。结论分三列：**观察事实**、**目标共享**、**已验证可移植性**。

## 结论摘要

| 模块 | Android | 主要 JVM 绑定 | 目标共享 | 已验证可移植性 |
|------|---------|---------------|----------|----------------|
| `core:model` | 无 | `UUID` / `Normalizer` / `Locale` / `ConcurrentHashMap` / `Closeable` | 同运行时继续共享；跨语言重实现或未来 KMP 候选 | **语义可移植**；**当前源码不可直接非 JVM 复用** |
| `core:otp` | 无 | JCE `Mac` / `SecretKeySpec`；`ByteBuffer` | 跨语言靠 RFC + 向量；JVM 继续用现模块 | **RFC 6238 语义可对齐**（`TotpTest` 18 组）；**源码跨运行时否** |
| `core:crypto` | 无 | `bcprov-jdk18on` SCrypt；JCE AES-GCM；`SecureRandom` | 跨语言一致性（格式 + 向量） | **XALE/scrypt/AES-GCM 须独立实现 + 向量**；**源码跨运行时否** |

共同：无 `android.*`、无网络、无文件 I/O；模块均为 `kotlin("jvm")`。测试为 JUnit/JVM（`:core:model:test` / `:core:otp:test` / `:core:crypto:test`，可用 `-PcoreOnly`）。列出命令 ≠ 本评估已跑 CI。

## 分模块证据

### `core:model`

- 源码：`Token.kt`、`TokenSearch.kt`；构建无生产第三方依赖。
- 观察：`SecretBytes` 用 `synchronized` + `Closeable`；搜索用 `Normalizer.NFKC`、`Locale.ROOT`、`ConcurrentHashMap`；`TokenEntry.id` 用 `UUID`。
- 副作用：进程内缓存/锁；无时钟/网络/FS。
- 建议：Android/JVM 保持现依赖。跨语言复制关闭语义与 NFKC 规则；勿假设可直接引用该 AAR/JAR。

### `core:otp`

- 源码：`Totp.kt`、`Base32.kt`；依赖 `:core:model`。
- 观察：HMAC 经 JCE；时间由调用方传入（无系统时钟）；Base32 为纯逻辑 + `ByteArrayOutputStream`。
- 向量：`TotpTest.kt` 内嵌 RFC 6238 附录 B 共 18 组；缺语言无关夹具/runner（见 [golden-vectors-inventory](golden-vectors-inventory.md)）。
- 建议：他运行时按 RFC +（未来）导出向量实现；不把 JCE 调用当可移植核心。

### `core:crypto`

- 源码：`Envelope.kt`（XALE）；生产依赖 `org.bouncycastle:bcprov-jdk18on:1.83`。
- 观察：密码模式固定 scrypt N=32768；密钥模式 AES-256-GCM + AAD；`SecureRandom` 产 nonce/salt/key。
- 测试：`EnvelopeTest.kt` 行为测；**无**与 `account-key-v1.json` 同级的跨语言夹具。
- 边界：account-key 的 Argon2id/HKDF 在 `core/account/.../AccountKeys.kt`（亦用 BC + 本模块 `Envelope`）。本 Issue **不**改 `account`；若要对齐 CryptoEngine 全路径，另开 account 切片评估。
- 建议：跨端必须复现信封字节语义；优先补语言无关向量，而不是先迁 KMP。

## 明确不做 / 下一步

不做：KMP 落地、空 SDK、目录搬迁、Harmony、Phase 3 CI 门禁、改生产代码。

建议后续（另 Issue）：（1）可选 `core:account` 密钥派生切片评估；（2）Phase 3：OTP/XALE（及 account-key）语言无关向量与校验入口。
