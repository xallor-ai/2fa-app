# Golden Vectors 现状清单

更新：2026-11-28。  
状态：盘点现有落点与缺口；**本阶段不搬迁文件**。跨平台原则见 [cross-platform-architecture](cross-platform-architecture.md)。

## 定位

Golden Vectors 是**跨平台一致性验证基准**：

- 同一 TOTP 输入 → 同一 OTP  
- 同一密钥派生输入 → 同一结果  
- 同一加密 envelope → 可正确解析  
- 备份 / 同步合并 / 删除与冲突边界行为一致  

它们不是「仅 Android 单测夹具」。未来即使 ArkTS / TypeScript 独立实现，也必须跑同一套（或等价导出的）向量。

## 当前已知落点

| 领域 | 当前位置 | 生成 / 校验入口 | 覆盖说明（据现有文档） |
|------|----------|-----------------|------------------------|
| Account key / 快照包装 | `core/account/src/test/resources/account-key-v1.json` | `scripts/account-key-vectors.py`；Kotlin 测与独立 Python/OpenSSL oracle | Argon2id、HKDF、根钥包装、管理证明、快照；公开测试数据。见 [account-key-protocol](../account-key-protocol.md)、[client-sdk-contract](../client-sdk-contract.md) |
| Account key 使用方 | 同上夹具 | `scripts/tests/test_release_account_*.py`、release oracle | 发布/恢复路径对照；非全矩阵替代 |
| OTP | 主要在 `core:otp` 单元测试内（模块本地） | Gradle `:core:otp` 测试 | **尚未**提升为独立、语言无关的 `protocol/vectors/otp` 目录 |
| Import / otpauth | `core:import` 测试与资源 | 模块测试 | 跨语言导出格式待整理 |
| Sync merge / journal | `core:sync` 测试 | 模块测试 | 合并、tombstone、幂等边界多为代码内断言；缺统一向量包 |
| Backup envelope | `core:backup` / 专项证据 | 模块与设备专项 | 跨端恢复向量未单列目录 |
| Wire / JS 安全整数 | `protocol` 与相关测试 | protocol / account-client 边界测 | epoch/revision ≤ JS 安全整数已有治理；见契约文 |

## 目标组织（未来，非本 PR）

建议最终收敛为（名称可微调，关键是**单点权威**）：

```text
protocol/vectors/          # 或 docs 旁同等 SSOT，由工程选定一处
  otp/
  crypto/
  account/
  backup/
  sync/
```

迁移时：保留旧路径兼容或一次性更新引用；每个平台 CI 必须能执行同一向量集。

## 本阶段明确不做

- 不移动 `account-key-v1.json`  
- 不新建空的 `protocol/vectors/**` 目录充门面  
- 不宣称「全领域向量已齐备」  

## 缺口（供 Phase 3 Issue）

1. OTP / import / sync / backup 缺少与 account-key 同级的**可独立运行**跨语言夹具。  
2. 向量与平台实现的**统一校验入口**（文档级命令 + CI job）未单列。  
3. 各端（含未来 Harmony）强制跑同一套向量的门禁未建立。  
