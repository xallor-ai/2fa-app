# 云恢复切点矩阵（2026-11-18）

范围：Debug / API30 / 专用 AVD / 本地 CIO、SQLite、SMTP。产品 APK 与 androidTest 全哈希固定；24 个组合由两种恢复方式 × 同步开关 × 选择记录状态 × 切点组成。

主窗口执行其中 15 组；独立窗口逐项复核这 15 组原始产物，并以冻结资源代码 `8e137a9` 独立串行执行其余 9 组。复核与重新执行分开记账，未把 receipt 的 passed 标记当作单独充分证据。

- 产品 APK：`155409e17275b95c526c3d1ed17b28eaf7efbadf31c253712afb633bf7baee77`
- androidTest APK：`02bf32cad990f8e7e4b37a371cd051c0b3dee2b8d9198473f2df7718c67df081`

| 恢复方式 | 同步 | 切点 | selector | 执行窗口 | 秒 | 原始 receipt |
|---|---|---|---|---|---:|---|
| password | 关闭 | before | legacy | 独立 | 188.12 | [通过](../../evidence/local/independent-cloud-matrix-2026-11-18/password-disabled-legacy-before/receipt.json) |
| password | 关闭 | before | damaged | 独立 | 230.58 | [通过](../../evidence/local/independent-cloud-matrix-2026-11-18/password-disabled-damaged-before/receipt.json) |
| password | 关闭 | before | missing | 独立 | 173.19 | [通过](../../evidence/local/independent-cloud-matrix-2026-11-18/password-disabled-missing-before/receipt.json) |
| password | 关闭 | after | legacy | 独立 | 250.36 | [通过](../../evidence/local/independent-cloud-matrix-2026-11-18/password-disabled-legacy-after/receipt.json) |
| password | 关闭 | after | damaged | 独立 | 159.83 | [通过](../../evidence/local/independent-cloud-matrix-2026-11-18/password-disabled-damaged-after/receipt.json) |
| password | 关闭 | after | missing | 独立 | 155.74 | [通过](../../evidence/local/independent-cloud-matrix-2026-11-18/password-disabled-missing-after/receipt.json) |
| password | 开启 | before | legacy | 主窗口（已独立复核） | 324.81 | [通过](../../evidence/local/governance-cloud-before-legacy-password-on-retry-2026-11-18/receipt.json) |
| password | 开启 | before | damaged | 主窗口（已独立复核） | 339.64 | [通过](../../evidence/local/governance-cloud-before-damaged-password-on-retry-2026-11-18/receipt.json) |
| password | 开启 | before | missing | 主窗口（已独立复核） | 319.61 | [通过](../../evidence/local/governance-cloud-before-missing-password-on-retry-2026-11-18/receipt.json) |
| password | 开启 | after | legacy | 主窗口（已独立复核） | 111.17 | [通过](../../evidence/local/governance-cloud-after-legacy-password-on-2026-11-18/receipt.json) |
| password | 开启 | after | damaged | 主窗口（已独立复核） | 99.5 | [通过](../../evidence/local/governance-cloud-after-damaged-password-on-2026-11-18/receipt.json) |
| password | 开启 | after | missing | 主窗口（已独立复核） | 111.92 | [通过](../../evidence/local/governance-cloud-after-missing-password-on-2026-11-18/receipt.json) |
| email-recovery-key | 关闭 | before | legacy | 主窗口（已独立复核） | 145.17 | [通过](../../evidence/local/governance-cloud-before-legacy-email-off-2026-11-18/receipt.json) |
| email-recovery-key | 关闭 | before | damaged | 主窗口（已独立复核） | 133.7 | [通过](../../evidence/local/governance-cloud-before-damaged-email-off-2026-11-18/receipt.json) |
| email-recovery-key | 关闭 | before | missing | 主窗口（已独立复核） | 158.0 | [通过](../../evidence/local/governance-cloud-before-missing-email-off-2026-11-18/receipt.json) |
| email-recovery-key | 关闭 | after | legacy | 主窗口（已独立复核） | 139.5 | [通过](../../evidence/local/governance-cloud-after-legacy-email-off-2026-11-18/receipt.json) |
| email-recovery-key | 关闭 | after | damaged | 主窗口（已独立复核） | 153.7 | [通过](../../evidence/local/governance-cloud-after-damaged-email-off-2026-11-18/receipt.json) |
| email-recovery-key | 关闭 | after | missing | 主窗口（已独立复核） | 141.64 | [通过](../../evidence/local/governance-cloud-after-missing-email-off-2026-11-18/receipt.json) |
| email-recovery-key | 开启 | before | legacy | 独立 | 174.08 | [通过](../../evidence/local/independent-cloud-matrix-2026-11-18/email-recovery-key-enabled-legacy-before/receipt.json) |
| email-recovery-key | 开启 | before | damaged | 独立 | 184.5 | [通过](../../evidence/local/independent-cloud-matrix-2026-11-18/email-recovery-key-enabled-damaged-before/receipt.json) |
| email-recovery-key | 开启 | before | missing | 独立 | 197.83 | [通过](../../evidence/local/independent-cloud-matrix-2026-11-18/email-recovery-key-enabled-missing-before/receipt.json) |
| email-recovery-key | 开启 | after | legacy | 主窗口（已独立复核） | 112.11 | [通过](../../evidence/local/governance-cloud-after-legacy-email-on-2026-11-18/receipt.json) |
| email-recovery-key | 开启 | after | damaged | 主窗口（已独立复核） | 156.03 | [通过](../../evidence/local/governance-cloud-after-damaged-email-on-2026-11-18/receipt.json) |
| email-recovery-key | 开启 | after | missing | 主窗口（已独立复核） | 167.75 | [通过](../../evidence/local/governance-cloud-after-missing-email-on-2026-11-18/receipt.json) |

24/24 个唯一组合均有对应成功产物；完整覆盖仅限上述固定 APK 和 API30 本地测试条件。任何失败目录都不能被后续成功覆盖。

## 独立核验边界

完整独立汇总：`evidence/local/independent-cloud-matrix-2026-11-18/independent-final-summary.json`；新增 9 组审计：`evidence/local/independent-cloud-matrix-2026-11-18/independent-nine-evidence-audit.json`。原始 15 组复核报告：`evidence/local/independent-cloud-matrix-2026-11-18/prior-fifteen-evidence-audit.json`。检查包括恢复方式/selector/cut/sync 绑定、真实 FileChannel gate 与 force-stop 时间、预期中断和冷启动 JUnit、新 PID、账号 root 与 baseline、旧密文保持、quiet window 请求序列、最终云版本与密文、APK 和设备产物 SHA-256、观察到的模拟器/后端进程身份以及 PIN/reverse/ADB 收尾。

后端 root-only 修复允许已确认出生时间的 JVM 根没有子进程；`8e137a9` 额外拒绝从未观察到 root 身份的空进程树。较早 15 组逐项检查了真实 tracked 记录，没有继承空树成功。

## 保留失败

2026-11-18 的 backend descendant 要求导致的假阴性目录：
- `evidence/local/governance-cloud-before-legacy-password-on-2026-11-18/receipt.json`

更早 after-01/02 的业务/时序失败及 auto-01 外部目录拒绝仍保留在原 evidence。后续成功没有覆盖或改写它们。

本表不证明真实手机、生物识别、高 OS、公网邮件/TLS、远端 CI 或正式发布。文件路径指向本机忽略的 evidence，源码交付包不包含原始运行数据库或凭据。
