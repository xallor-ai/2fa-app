# 跨平台架构原则（产品仓库定位）

更新：2026-11-29。  
状态：**架构定位与治理约束**；不表示 Web / macOS / 小程序客户端、完整 Harmony 客户端或跨语言共享源码已实现。Harmony 自 Issue #8 起有**只读适配验证版**（`clients/harmony`，Phase 4 spike，ArkTS 按协议与 Golden Vectors 独立实现，设备运行未验证），其余实现仍按 [current-state](../current-state.md) **deferred**，除非后续 Issue 明确启动。

本文回答：如何把本仓从「Android App + Server」治理成「多平台可自然加入、核心语义不分叉」的产品仓库——**不是**先伪装成已支持多平台的 Monorepo。

## 仓库定位

**Cross-platform Authenticator Product Repository**

统一维护：产品契约、领域核心、安全与同步协议、服务端能力，以及（未来）各平台客户端实现。各平台共享领域规则与协议语义，通过平台适配接入操作系统能力。

直接影响：

1. **Android 是第一个平台客户端**，不是整个产品架构的中心。
2. **可移植的是领域语义与产品/wire 契约**，不是默认每个 `core:*` Gradle 模块都必须变成平台无关源码。当前 `core:*` 仍是 Android/JVM 实现基础；`core:account-client` 含 HTTP 基础设施，`core:vault` / `core:sync` 含持久化或协调职责。跨语言复用需证据，见 [platform-dependency-matrix](platform-dependency-matrix.md)。
3. **产品契约（协议文档、密文格式、同步语义、Golden Vectors）** 是所有平台必须遵守的共同真相。仓库内 `protocol/` 模块是这些契约的 **Kotlin/JVM 实现**（见 `protocol/build.gradle.kts`），不能假设其他运行时可直接消费该库。
4. Harmony / Web 等可有独立 UI 与系统适配，**不得**各自定义业务规则或密文语义。
5. **`server` 是独立服务端边界**，通过产品契约与客户端协作，不是客户端共享核心的一部分。

单仓解决协作与「一份真相」；**共享核心**解决协议实现、业务规则、加密语义与跨端一致性。二者不可混为一谈。

## 概念分层

Product Contracts（协议文档 / formats / Golden Vectors；JVM 落点 `protocol/`）**横向约束**各层与 Server，不是 Domain Core 的运行时下层依赖。下图不是 Gradle 图；生产边仍以 [architecture.md](../architecture.md) / `scripts/check-repository.py` 的 `EDGES` 为准。

```text
                 Product Contracts
            (docs + vectors；JVM: protocol/)
           ↙         ↓          ↘
Platform Clients → Platform Adapters → Shared Domain Core
  Android now；                         (语义；非每个 core:* 整体可移植)
  others deferred
                ↘
                 Server
```

| 层 | 现有落点 | 跨平台要求 |
|----|----------|------------|
| Product Contract | `docs/*-protocol.md`、`formats.md`、向量；JVM `protocol/` | 各端共守语义；他运行时按契约自实现，不默认吃 JVM 库 |
| Domain Core（语义） | `model`/`otp`/`import`/`crypto`/`account` 及 sync/vault 规则切片 | 能共享实现则共享；否则语义 + 向量 |
| Storage / Client infra | `vault`/`backup`/`account-client`、sync 中的 I/O·协调 | 规则共享；文件/HTTP/Keystore 平台化 |
| Platform | `app`；未来 `clients/<platform>` | UI / 系统能力独立 |
| Server | `server/` | 不并入客户端 core |

原则：共享实现优先；否则协议 + Golden Vectors。禁止无消费者的空 SDK/ports。领域代码不依赖具体平台适配器。

## 平台能力边界（语义契约）

下列能力是架构边界，**不要求**本阶段立刻落成一套 Kotlin `interface` 文件。语义必须先于方法签名。

与 [client-sdk-contract](../client-sdk-contract.md) **端口表同名项必须同义**；本文另列 BackupStorage / Lifecycle / Clipboard / QrScan 等扩展语义边界，**不宣称两表完全相同**，也不要求立刻新增接口。

### 与 client-sdk-contract 对齐的端口

| 能力 | 主要职责 | 语义要点（示例） |
|------|----------|------------------|
| Transport | HTTPS、响应限额、取消、刷新单飞 | 重试与幂等边界；取消后不得发布结果 |
| CryptoEngine | Argon2id / HKDF / XALE / AES-GCM | 与 `account-key-v1` 向量一致；不得静默降级算法或参数 |
| KeyProtection | 设备密钥保护、解锁与用户认证 | 密钥能否导出；何时需用户认证；锁定后如何拒绝使用 |
| VaultStorage | 本地 Vault 持久化、事务、查询 | 原子性、并发、删除与迁移；失败不得空库覆盖 |
| SessionStore | 会话材料安全保存 | 不把 root key 当普通会话字段 |
| Clock | 当前时间与精度 | OTP period、撤销窗口、boot/monotonic |
| OtpReader | **本地解密后**按算法、digits、period **生成 OTP code** | 不是二维码扫描；输入为已解密种子与参数，输出为 code |

### 额外语义边界（本文件补充）

| 能力 | 主要职责 | 语义要点（示例） |
|------|----------|------------------|
| BackupStorage | 备份读写与导入导出 | 预览/去重门禁；与主库替换边界 |
| Lifecycle | 前后台、锁定、进程终止 | 切后台/锁屏时 Vault 如何保护 |
| Clipboard | 复制 OTP 与敏感清理 | 寿命与锁定后清理 |
| QrScan / ImportCapture | 相机扫码或文件导入，产出 URI/载荷 | 只产出可解析输入；OTP 仍由 OtpReader / 领域 OTP 计算 |

最重要：`KeyProtection`、`VaultStorage`、`Transport`、`Lifecycle`，以及加密路径上的 `CryptoEngine`。

### Vault 的两个概念

- **Vault Domain**：业务规则、实体、操作语义（应尽量平台无关）。
- **Vault Storage**：平台持久化（Android 文件/锁、Harmony 存储等）。

若 `core:vault` 已大致分离，**不为命名而拆模块**；用依赖审查确认（见矩阵）。密钥协议规则平台无关；**设备上的保护方式**（Keystore / Harmony 安全存储 / Web）属 KeyProtection。

## 共享代码技术路线（本阶段只定原则）

| 路线 | 含义 | 本阶段态度 |
|------|------|------------|
| 同运行时复用 | Android / JVM 继续直接依赖现有 Kotlin `core:*` | 已具备，保持 |
| KMP 共享实现 | 适合的模块进入 `commonMain`，再评估鸿蒙互操作 | **可验证，不承诺** |
| 跨语言共享协议 | Kotlin 与 ArkTS/TS 各自实现，靠契约 + Golden Vectors | **必须具备的兜底** |
| TypeScript 作为唯一核心 | Android/Harmony 再接入 | **不作为默认选择** |

Harmony 以 ArkTS 为主时，不能假设现有 Gradle JVM 模块（含 `protocol`）可被直接引用。实际选择的是上表第三行：`clients/harmony/core` 用 ArkTS/TypeScript 子集**独立实现**协议（SHA-2/HMAC/HKDF/AES-GCM/scrypt/Argon2id、XALE、账号密钥协议、同步文档、只读 `CloudVaultReader`、TOTP/Base32），平台相关代码只在 `clients/harmony/entry`（由 `scripts/check-repository.py` 强制：核心不得导入 `@kit.*`/`@ohos.*`/`@system.*`/`node:`）。`account`/`sync` 的 Kotlin 生产实现未改动。

Harmony 端 `CryptoProvider` 的熵源来自 `cryptoFramework`，其余原语使用与向量一同验证的可移植实现；Argon2id（64 MiB）在 taskpool 工作线程执行，由 `CloudVaultReader` 的 `PasswordDeriver` 钩子注入。cryptoFramework 加速尚未做，做时必须通过同一批向量。

## Golden Vectors

跨平台一致性的验证基准，不是「某个平台自己的单测数据」。

当前落点与覆盖清单见 [golden-vectors-inventory](golden-vectors-inventory.md)。  
语言无关的新夹具放在 `protocol/vectors/`（目前：`otp/totp-v1.json`、`crypto/xale-v1.json`，由 `scripts/harmony-vectors.py` 独立重算并被 ArkTS 核心消费）；既有夹具（如 `account-key-v1.json`）**未搬迁**，由 Harmony 测试按原路径读取。

## 工程约束（Do / Do not）

**Do**

- 保持单一仓库 `xallor-ai/2fa-app`。
- 协议与密文语义变更走同一产品审查，并更新向量/兼容说明。
- 平台适配不得反向依赖 `app` 实现细节作为「核心」。
- 文档只陈述已实现能力；未来客户端标 deferred。

**Do not（本阶段及未经验证前）**

- 全量迁移 KMP、创建空 Harmony SDK / 无消费者的 ports 包。
- 为整齐把 `app/` 迁到 `clients/android/`。
- 用 ArkTS 重写全部 Kotlin core（`clients/harmony` 目前只覆盖只读路径所需的最小切片）。
- 先做 Harmony UI、后补安全与向量对齐。
- 在文档中宣称多端客户端或共享 KMP 核心「已经完成」。

## 建议阶段（后续 Issue，非本文交付）

下列阶段是**提案**；Phase 2+、平台选型、新 CI 门禁、向量搬迁与客户端实现须另开独立 Issue，本 PR 不授权启动。

1. **Phase 1（本文）**：架构定位、原则、矩阵占位、向量清单。  
2. **Phase 2**：`otp`/`model`/`crypto` 可移植性评估 — 见 [phase2-portability-otp-model-crypto](phase2-portability-otp-model-crypto.md)（Issue #3）。  
3. **Phase 3**：向量提升为跨平台工程基础设施 + CI 入口。  
4. **Phase 4**：最小 Harmony spike（安全存储 / OTP / 生命周期）— 已按 Issue #8 落地为 `clients/harmony`（DevEco 工程可构建；适配器仅编译验证，设备运行待验证）。  
5. **Phase 5**：正式 Harmony 客户端功能。

## 相关文档

- [architecture.md](../architecture.md) — 当前模块图与 Android/JVM 所有权（事实源）
- [client-sdk-contract.md](../client-sdk-contract.md) — 多端客户端能力与端口
- [platform-dependency-matrix.md](platform-dependency-matrix.md) — 模块依赖审查表
- [phase2-portability-otp-model-crypto.md](phase2-portability-otp-model-crypto.md) — Phase 2 三模块证据
- [golden-vectors-inventory.md](golden-vectors-inventory.md) — 向量现状
- [current-state.md](../current-state.md) — 实施范围与 deferred
