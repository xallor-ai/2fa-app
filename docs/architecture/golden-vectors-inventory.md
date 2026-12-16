# Golden Vectors 现状清单

更新：2026-11-29。  
状态：盘点现有落点与缺口；既有夹具**未搬迁**，Harmony spike（Issue #8）新增的语言无关夹具放在 `protocol/vectors/`。跨平台原则见 [cross-platform-architecture](cross-platform-architecture.md)。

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
| Account key / 包装 / 快照密文 | 固定互操作夹具 | `core/account/src/test/resources/account-key-v1.json` | `python scripts/account-key-vectors.py`（`cryptography==49.0.0` / `scripts/requirements-crypto.txt`；默认复算，`--write` 仅再生）。JVM：`./gradlew :core:account:test`（可用 `-PcoreOnly`）。消费者：`AccountKeysTest.kt`、`scripts/tests/test_release_account_enrollment.py`、`test_release_account_oracle.py`。 | Argon2id/HKDF/包装/管理证明/固定公开 `plaintext` 快照；见 [account-key-protocol](../account-key-protocol.md)。**不**证明 SyncDocument 合并或备份互操作。 |
| OTP (RFC 6238) 跨语言夹具 | 固定互操作夹具 | `protocol/vectors/otp/totp-v1.json`（TOTP 54 例：RFC 6238 附录 B 三种哈希、边界时间、>32-bit epoch、位数/周期；`remainingSeconds`；Base32 合法/畸形；被拒参数与负时间） | `python scripts/harmony-vectors.py`（Python `hmac`/`hashlib.scrypt` + `cryptography` AES-GCM，依赖同 `scripts/requirements-crypto.txt`；默认复算，`--write` 仅再生）。消费者：ArkTS `clients/harmony/core/test/otp-vectors.test.ts`。CI：`harmony-core` job。 | 独立 Python 重算与 ArkTS 同时通过。**尚无** Kotlin 消费者（JVM 仍用下行内嵌向量）。 |
| XALE v1 信封（raw / password） | 固定互操作夹具 | `protocol/vectors/crypto/xale-v1.json`（固定 nonce 的 raw-key 与 scrypt N=32768,r=8,p=1 密码信封，逐字节重封；一组必须以通用错误拒绝的篡改/截断/上下文错配例） | 同上脚本。消费者：`clients/harmony/core/test/xale-vectors.test.ts`。 | 固定 nonce 只用于测试（`sealInternal` 不对外导出）。**尚无** Kotlin 消费者。 |
| OTP (RFC 6238) | 代码内嵌参考向量 | `core/otp/src/test/kotlin/com/xallor/otp/TotpTest.kt`（附录 B **18** 组，含 >32-bit epoch）；另有同目录 `Base32Test.kt` | `./gradlew :core:otp:test`（可用 `-PcoreOnly`）。无跨语言 runner。 | JVM 已有 RFC 参考用例；语言无关夹具见上行（Kotlin 侧消费待做）。 |
| Import / otpauth | 行为测试 | `OtpUriTest.kt`、`GoogleMigrationTest.kt`、`DuplicateDetectorTest.kt`、`PendingImportTest.kt`、`ManualTokenTest.kt`（`core/import/src/test/kotlin/com/xallor/importer/`） | `./gradlew :core:import:test` | 无独立跨语言夹具。 |
| Sync merge / journal | 行为测试 | `VaultMergeTest.kt`、`SyncDocumentTest.kt`、`SyncJournalStoreTest.kt`、`JournalRecordTest.kt`（均在 `core/sync/src/test/kotlin/com/xallor/sync/`） | `./gradlew :core:sync:test` | 代码内断言；**无**统一向量包。 |
| Backup envelope | 行为测试 | `core/backup/src/test/kotlin/com/xallor/backup/BackupTest.kt`、`ProfileBackupTest.kt`；设备专项 [release-backup-validation](../release-backup-validation.md) | `./gradlew :core:backup:test` | 无跨端向量目录。 |
| Wire / JS 安全整数 | 行为测试 | `protocol/src/test/kotlin/com/xallor/protocol/SyncProtocolTest.kt`（`MAX_JSON_SAFE_INTEGER`）；边界行为：`core/account-client/src/test/kotlin/com/xallor/client/AccountClientTest.kt`、`AccountSyncRemoteTest.kt`。契约说明见 [client-sdk-contract](../client-sdk-contract.md)。**无**独立向量文件。 | `./gradlew :protocol:test`；`./gradlew :core:account-client:test` | epoch/revision ≤ JS 安全整数的 JVM 门禁；非跨语言夹具。 |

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
- 不新建空的 `protocol/vectors/**` 目录充门面（`otp/`、`crypto/` 现已有真实夹具与消费者，其余子目录仍不预建）  
- 不宣称「全领域向量已齐备」  
- 不把 account-key 夹具的固定 `plaintext` 表述为 sync/backup 互操作已覆盖  

## 缺口（供 Phase 3 Issue）

1. OTP 虽有 RFC 内嵌向量，仍缺少与 account-key 同级的**可独立运行**跨语言夹具；import / sync / backup 同样缺少。  
2. 向量与平台实现的**统一校验入口**（文档级命令 + CI job）未单列。  
3. Harmony 已有门禁（CI `harmony-core`：`scripts/harmony-vectors.py` + ArkTS 核心测试，含 `account-key-v1.json`）；Android/JVM 尚未消费 `protocol/vectors/`，其余平台门禁未建立。  
