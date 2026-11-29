# Golden Vectors 现状清单

更新：2026-11-29。  
状态：盘点现有落点与缺口；**本阶段不搬迁文件**。跨平台原则见 [cross-platform-architecture](cross-platform-architecture.md)。

## 定位

Golden Vectors 是**跨平台一致性验证基准**：

- 同一 TOTP 输入 → 同一 OTP  
- 同一密钥派生输入 → 同一结果  
- 同一加密 envelope → 可正确解析  
- 备份 / 同步合并 / 删除与冲突边界行为一致（目标；多数领域尚未有语言无关夹具）

它们不是「仅 Android 单测夹具」。未来即使 ArkTS / TypeScript 独立实现，也必须跑同一套（或等价导出的）向量。

## 向量形态（本清单区分）

| 形态 | 含义 |
|------|------|
| 固定互操作夹具 | 独立文件（如 JSON），可被多实现复算 |
| 代码内嵌参考向量 | 测试源码中硬编码期望值（如 RFC 表） |
| 行为测试 | 断言算法/流程正确，但无可独立导出的跨语言夹具 |

列出命令**不等于**本 PR 已执行该命令。

## 当前已知落点

| 领域 | 形态 | 源路径 | 现有校验入口 | 覆盖与局限 |
|------|------|--------|--------------|------------|
| Account key / 包装 / 快照密文 | 固定互操作夹具 | `core/account/src/test/resources/account-key-v1.json` | 默认校验：`python scripts/account-key-vectors.py`（需 `cryptography==49.0.0`，见 `scripts/requirements-crypto.txt`）。`--write` **仅**用于故意再生夹具，不是日常校验。JVM：`./gradlew :core:account:test`（或 `./gradlew -PcoreOnly :core:account:test`）。消费者：`core/account/src/test/kotlin/com/xallor/account/AccountKeysTest.kt`、`scripts/tests/test_release_account_enrollment.py`、`scripts/tests/test_release_account_oracle.py`（及 release oracle 路径）。 | Argon2id、HKDF、根钥包装、管理证明、对**固定公开字符串** `plaintext` 的快照包装。见 [account-key-protocol](../account-key-protocol.md)。**不**建立 SyncDocument 序列化/合并或备份互操作证明。 |
| OTP (RFC 6238) | 代码内嵌参考向量 | `core/otp/src/test/kotlin/com/xallor/otp/TotpTest.kt`（附录 B 全部 **18** 组算法×时间戳，含 >32-bit epoch） | `./gradlew :core:otp:test`（或 `./gradlew -PcoreOnly :core:otp:test`）。无独立跨语言 runner。 | OTP 参考用例**已存在**于 JVM 测试；缺口是共享的语言无关夹具/runner（例如未来 `protocol/vectors/otp`），不是「没有 OTP 向量」。另有 `Base32Test.kt`。 |
| Import / otpauth | 行为测试（+ 模块内资源若有） | `core/import/src/test/kotlin/com/xallor/importer/`（`OtpUriTest.kt`、`GoogleMigrationTest.kt`、`DuplicateDetectorTest.kt`、`PendingImportTest.kt`、`ManualTokenTest.kt`） | `./gradlew :core:import:test`（`-PcoreOnly` 适用时同左） | 解析/去重/迁移行为；**无**与 account-key 同级的独立跨语言夹具目录。 |
| Sync merge / journal | 行为测试 | `core/sync/src/test/kotlin/com/xallor/sync/`（如 `VaultMergeTest.kt`、`SyncDocumentTest.kt`、`SyncJournalStoreTest.kt`、`JournalRecordTest.kt` 等） | `./gradlew :core:sync:test` | 合并、tombstone、幂等等多为代码内断言；**无**统一向量包。 |
| Backup envelope | 行为测试 | `core/backup/src/test/kotlin/com/xallor/backup/BackupTest.kt`、`ProfileBackupTest.kt`；设备专项见 `docs/release-backup-validation.md` 等 | `./gradlew :core:backup:test`；设备路径见对应专项文档 | 跨端恢复向量未单列目录。 |
| Wire / JS 安全整数 | 行为测试 + 产品契约 | `protocol` 模块与 `core:account-client` 边界测试；治理说明见 [client-sdk-contract](../client-sdk-contract.md) | `./gradlew :protocol:test`；account-client 相关 `:core:account-client:test` | epoch/revision ≤ JS 安全整数已有治理；非独立向量文件。 |

## 校验命令速查（文档级）

```text
# Account-key 固定夹具：复算校验（不写盘）
# 依赖：pip install -r scripts/requirements-crypto.txt  → cryptography==49.0.0
python scripts/account-key-vectors.py

# 故意发布新夹具时才使用（非普通验证）
python scripts/account-key-vectors.py --write

# JVM 模块测试示例（列出 ≠ 本 PR 已跑）
./gradlew -PcoreOnly :core:otp:test :core:account:test
```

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

迁移时：保留旧路径兼容或一次性更新引用；每个平台 CI 必须能执行同一向量集。迁移动作与新 CI 门禁属 Phase 3+，须另开 Issue。

## 本阶段明确不做

- 不移动 `account-key-v1.json`  
- 不新建空的 `protocol/vectors/**` 目录充门面  
- 不宣称「全领域向量已齐备」  
- 不把 account-key 夹具的固定 `plaintext` 表述为 sync/backup 互操作已覆盖  

## 缺口（供 Phase 3 Issue）

1. OTP 虽有 RFC 内嵌向量，仍缺少与 account-key 同级的**可独立运行**跨语言夹具；import / sync / backup 同样缺少。  
2. 向量与平台实现的**统一校验入口**（文档级命令 + CI job）未单列。  
3. 各端（含未来 Harmony）强制跑同一套向量的门禁未建立。  
