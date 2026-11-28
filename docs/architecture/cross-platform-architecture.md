# 跨平台架构原则（产品仓库定位）

更新：2026-11-28。  
状态：**架构定位与治理约束**；不表示 Harmony / Web / macOS / 小程序客户端或跨语言共享源码已实现。实现仍按 [current-state](../current-state.md) **deferred**，除非后续 Issue 明确启动。

本文回答：如何把本仓从「Android App + Server」治理成「多平台可自然加入、核心语义不分叉」的产品仓库——**不是**先伪装成已支持多平台的 Monorepo。

## 仓库定位

**Cross-platform Authenticator Product Repository**

统一维护：产品契约、领域核心、安全与同步协议、服务端能力，以及（未来）各平台客户端实现。各平台共享领域规则与协议语义，通过平台适配接入操作系统能力。

直接影响：

1. **Android 是第一个平台客户端**，不是整个产品架构的中心。
2. **`core:*` 应逐步成为平台无关的领域核心**（当前实现仍以 Android/JVM 为主；跨语言复用需证据，见 [platform-dependency-matrix](platform-dependency-matrix.md)）。
3. **`protocol`、加密格式、同步语义、Golden Vectors** 是所有平台必须遵守的共同契约。
4. Harmony / Web 等可有独立 UI 与系统适配，**不得**各自定义业务规则或密文语义。
5. **`server` 是独立服务端边界**，通过产品契约与客户端协作，不是客户端共享核心的一部分。

单仓解决协作与「一份真相」；**共享核心**解决协议实现、业务规则、加密语义与跨端一致性。二者不可混为一谈。

## 三层结构

```text
Platform Clients     Android（现有 app）· Harmony / Web（deferred）
        ↓
Platform Adapters    KeyProtection · VaultStorage · Transport · Lifecycle · …
        ↓
Shared Domain Core   OTP · Model · Import · Crypto · Account · Sync（语义）
        ↓
Product Contracts    protocol · formats · account-key / sync 协议 · Golden Vectors

Server ──(via Product Contracts)── 客户端
```

| 层 | 现有落点 | 跨平台要求 |
|----|----------|------------|
| Product Contract | `protocol/`、`docs/*-protocol.md`、`docs/formats.md`、向量脚本与夹具 | 所有平台共同遵守；单点维护 |
| Domain Core | `core:model`、`otp`、`import`、`crypto`、`account`、`sync` 等 | 尽可能共享**实现**；不能共享时共享**语义 + 向量** |
| Storage / Client infra 边界 | `core:vault`、`backup`、`account-client` | 规则共享；文件/HTTP/Keystore 实现平台化 |
| Platform | `app`；未来 `clients/harmony` 等 | UI、系统能力、生命周期独立实现 |
| Server | `server/` | 不并入客户端 core |

原则：**共享实现优先；无法共享时通过协议与 Golden Vectors 保持一致。** 不允许为跨平台引入**没有实际消费者**的抽象接口或空 SDK。

## 平台能力边界（语义契约）

下列能力是架构边界，**不要求**本阶段立刻落成一套 Kotlin `interface` 文件。语义必须先于方法签名。

| 能力 | 主要职责 | 语义要点（示例） |
|------|----------|------------------|
| KeyProtection | 设备密钥保护、解锁与用户认证 | 密钥能否导出；何时需用户认证；锁定后如何拒绝使用 |
| VaultStorage | 本地 Vault 持久化、事务、查询 | 原子性、并发、删除与迁移；失败不得空库覆盖 |
| BackupStorage | 备份读写与导入导出 | 预览/去重门禁；与主库替换边界 |
| Transport | HTTPS、取消、超时、响应处理 | 重试与幂等边界；取消后不得发布结果 |
| SessionStore | 会话材料安全保存 | 不把 root key 当普通会话字段 |
| Clock | 当前时间与精度 | OTP period、撤销窗口、boot/monotonic |
| OtpReader | 二维码扫描与内容识别 | 只产出 URI/载荷；OTP 仍本地计算 |
| Lifecycle | 前后台、锁定、进程终止 | 切后台/锁屏时 Vault 如何保护 |
| Clipboard | 复制 OTP 与敏感清理 | 寿命与锁定后清理 |

最重要：`KeyProtection`、`VaultStorage`、`Transport`、`Lifecycle`。  
与 [client-sdk-contract](../client-sdk-contract.md) 中的端口表一致；本文强调**语义**，契约文强调调用边界。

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

Harmony 以 ArkTS 为主时，不能假设现有 Gradle JVM 模块可被直接引用。后续单独 Issue 做最小可移植性评估（优先 `otp` / `model` / `crypto` 相关切片）；**暂不**改 `account`/`sync` 生产实现。

## Golden Vectors

跨平台一致性的验证基准，不是「某个平台自己的单测数据」。

当前落点与覆盖清单见 [golden-vectors-inventory](golden-vectors-inventory.md)。  
未来可将权威夹具收敛到 `protocol/vectors/`（或同等单点）；**本阶段不搬迁文件**，只定位与缺口。

## 工程约束（Do / Do not）

**Do**

- 保持单一仓库 `xallor-ai/2fa-app`。
- 协议与密文语义变更走同一产品审查，并更新向量/兼容说明。
- 平台适配不得反向依赖 `app` 实现细节作为「核心」。
- 文档只陈述已实现能力；未来客户端标 deferred。

**Do not（本阶段及未经验证前）**

- 全量迁移 KMP、创建空 Harmony SDK / 无消费者的 ports 包。
- 为整齐把 `app/` 迁到 `clients/android/`。
- 提前创建完整 `clients/harmony` 工程或用 ArkTS 重写全部 Kotlin core。
- 先做 Harmony UI、后补安全与向量对齐。
- 在文档中宣称多端客户端或共享 KMP 核心「已经完成」。

## 建议阶段（后续 Issue，非本文交付）

1. **Phase 1（本文）**：架构定位、原则、矩阵占位、向量清单。  
2. **Phase 2**：`otp`/`model`/`crypto` 可移植性评估与最小验证。  
3. **Phase 3**：向量提升为跨平台工程基础设施 + CI 入口。  
4. **Phase 4**：最小 Harmony spike（安全存储 / OTP / 生命周期）。  
5. **Phase 5**：正式 Harmony 客户端功能。

## 相关文档

- [architecture.md](../architecture.md) — 当前模块图与 Android/JVM 所有权（事实源）
- [client-sdk-contract.md](../client-sdk-contract.md) — 多端客户端能力与端口
- [platform-dependency-matrix.md](platform-dependency-matrix.md) — 模块依赖审查表
- [golden-vectors-inventory.md](golden-vectors-inventory.md) — 向量现状
- [current-state.md](../current-state.md) — 实施范围与 deferred
