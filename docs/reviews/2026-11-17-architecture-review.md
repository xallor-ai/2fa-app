# Xallor 实现、重构与多端扩展评审

日期：2026-11-17。基线：`codex/r8-account-network`，`91d9f07e1b446da27f19adf40cf882bbdce4ef73`。

本次为三个独立只读审查方向加主审复核，不修改产品、协议或已有验收结果。范围包括 Android、核心/后端/扩展、测试工具/CI/文档。主目录 `C:/Users/andy.wang/Desktop/repo/2fa-app` 为 `f57c7cf`，隔离工作树比它多63个提交；应先明确合入/交接基线，不能把主目录当作本报告审过的最新版本。

验证：模块/导入/Git边界检查通过（`evidence/local/review-structure-2026-11-17.json`）；源码引用核对；用现有 ZXing 3.5.3/JDK17做无秘密公开字符串的二维码容量复现：7012 ASCII字节返回 `WriterException: Data too big`。未重跑 Gradle、Android、全量功能或远端CI；静态缺陷不冒充动态验收。未发现问题不代表全仓无缺陷。

## 总体判断

需要分阶段重构，不需要推倒重写。离线核心、账号传输、服务器密文存储、可选资料扩展已有有效模块边界；主要问题是 Android orchestration、字符串状态、并行演化的测试生命周期工具和多端契约尚未收敛。

生产 main 目录约89个 Kotlin文件、9802行（不含 profileEnabled/profileDisabled等变体目录；仅描述规模，不作为质量指标）。最大宿主文件 VaultViewModel 627行、AccountController 598行、MainActivity 520行。问题不是行数本身，而是多个独立生命周期/错误路径共用状态和取消机制。

## 确认问题与优先级

### F1 / P1：R8账号CI缺少许可验证输入的生成步骤

- `.github/workflows/verify.yml:31-40` 构建后直接调用 `verify-packaged-notices.py`，未运行 `thirdPartyInventory`。
- `scripts/verify-packaged-notices.py:10-14` 无条件读 `build/reports/third-party/inventory.json`；这是被忽略的构建产物，notice任务自身不生成它。
- 干净checkout会在许可检查前置文件缺失处失败。本地缓存可掩盖，actionlint无法证明运行依赖闭合。
- 建议：任务依赖显式化，干净目录验证；保持许可校验，不通过跳过检查消除失败。

### F2 / P2：合法长标签令牌打开迁移弹层可崩溃

- `app/src/main/java/com/xallor/app/MainActivity.kt:421,516-519` 在composition中直接编码二维码，无失败分支。
- `core/model/src/main/kotlin/com/xallor/model/Token.kt:59-60` 允许issuer/account各256字符；`OtpUri.kt:49-54` 将issuer编码两次、account一次。
- 使用两组各256个汉字的合法标签，导出URI约7012 ASCII字节；当前ZXing实测抛出容量异常。该异常发生在复制按钮的runCatching之前。
- 建议：独立Transfer状态和后台编码，失败保留URI复制入口，给出可理解的二维码不可用状态；不截断URI或密钥。增加合法长输入→打开弹层的Android保护测试。

### F3 / P2：同步设置保存失败可能留下永久会话暂停

- `AccountController.kt:555-559` 设置`syncHeld=true`，仅在`work(done=...)`成功回调释放。
- `work`在`305-308`即使操作失败也可重新读出有效账号状态，但只有failure为null才执行done。
- `requestSync`在`76`遇到syncHeld直接返回。一次持久化/绑定失败后，后续普通本地编辑或登录可能无法自动恢复调度。logout的相同持有模式也应检查。
- 建议：将hold建模为有生命周期的资源，在成功/失败/取消/读取失败分支按代次释放；不能只把成功回调搬到普通finally而忽略旧操作释放新hold的风险。补故障注入→读回成功→后续自动同步测试。

### F4 / P2：密钥访问锁覆盖了完整调用方计算

- `core/model/.../Token.kt:12-19` 的useBytes和close均同步；useBytes持锁执行整个回调。
- `SyncJournalStore.kt:368,386,408` 在回调内执行bulk AES，close也需取得同一锁；Android锁定/取消路径同步关闭journal。
- 静态上可导致主线程close等待后台加解密；未测得本次设备延迟，不能直接宣称ANR。嵌套两密钥比较还有反向加锁次序风险。
- 建议：短临界区复制密钥、临界区外计算，仍清除借用副本；保留存储提交gate和代次检查，单独证明关闭后不可提交。使用线程屏障测试关闭不等待bulk工作及迟到结果拒绝。

### F5 / P2：模拟器生命周期工具具有不同“已清理”语义

- 通用runner `android_emulator_tests.py`、并发与双设备 runner 现已使用 `OwnedEmulator` receipt；后端也统一读取 `BackendFixture` receipt。旧通用入口仍保留完整 hostBefore/hostAfter 参考，instrumentation/helper 使用有界 OwnedHostProcess，普通 Device harness 已从 CLI 提取。闭合范围与最终独立验证见[11-18 审查](2026-11-18-resource-governance-closure.md)。
- sync-crash/recovery-crash 已普通导入 `android_test_harness`，不再动态加载并发 CLI；该项架构债已闭合。
- 建议：提取普通可导入的OwnedEmulator/Device/BackendFixture模块，场景入口只编排。逐个迁移故障路径，保留文本/二进制传输差异与摘要校验，不合成一个无边界的大helper。

### F6 / P2：手动profile CI依赖声明已治理，仍需远端运行证据

- `.github/workflows/profile-live.yml:17-38` 已固定 Python 3.12，并通过 `requirements-process.txt` 做 hash-pinned 进程依赖安装；该项治理已落地，仍需依赖安装步骤在远端 workflow 中实际执行后才算 CI 运行证据。

### F7 / P2-P3：文件锁注册表不会回收已淘汰路径

- `EncryptedFileStore.kt:90,120` 全局ConcurrentHashMap永久保存Path与ReentrantLock。
- CloudMutationStore每次生成UUID journal，旧目录可以清除，但注册表对应Path仍存活；恢复目录同样增加路径。
- 单条成本小，长会话没有数量上界。建议有界striped锁或正确引用计数；不能在close里简单remove，避免破坏跨实例互斥。

### F8 / P2：后台删除当前详情对象会留下空白内容

- `MainActivity.kt:347-350` 对不存在的token只有nullable let，没有缺失状态或返回；底部导航在详情页隐藏。
- 同步可替换当前document，另一端删除后详情内容和可见返回按钮消失；系统Back仍可用，非不可恢复卡死。groupDelete有相似模式。
- 建议：按稳定ID路由，并对目标消失提供返回及说明，不继续持有旧TokenEntry。

## 冗余、死代码与应保留的代码

| 位置 | 分类 | 建议 |
|---|---|---|
| `DeletionHistory.readyDeletions`（原71-75） | 仅自身测试引用且与现行完整batch投影重复 | 本阶段已删除；保留 `SyncProjection.fromLocal` 作为同步唯一投影入口 |
| `VaultUiState.importSkipped`（52,320,349） | 只赋值/清空，无UI读取；已有importSkipReasons | 删除派生冗余状态，从Map计算总数 |
| `SettingRow(...value...)`（MainActivity 477-480） | 所有5处调用均不传value，分支未使用 | 删除未用参数/分支；不是整个组件死代码 |
| 多处TokenEntry ownedCopy与credential扫描 | 相同所有权规则分散；备份逐条线性去重 | 抽取例外安全的ownedCopy；按需要复用临时索引，不持久化种子hash |
| SyncRunner与store重复读/解密/合并校验 | 有意义的防线，但重复加载较多 | 事务内共享验证上下文，保留store独立CAS/一致性检查，不能直接去掉第二次校验 |
| test-brand-resource-gates/test-notice-gates | 独立负向工具未接入常用测试/CI入口 | 先明确维护命令或CI角色，不直接删除 |

没有发现需要整体删除的重复同步子系统。以下代码应保留：legacy vault.bin迁移、未知提交结果队列、独立cloud-actions记录、SyncRunner与CloudWriteRetry的不同策略、profileEnabled/profileDisabled工厂、Android manifest注册的provider和系统回调。文本引用少不等于死代码；反射、构建变体和框架入口必须一起核对。

## 多平台能力结论

当前是“模块化Android/JVM工程”，不是已经完成的跨平台客户端框架。

| 能力 | 当前复用程度 | 缺口 |
|---|---|---|
| 后端HTTP、密钥包、密文同步格式 | 可被其他语言实现 | 正式语言无关schema、版本策略及完整互操作用例 |
| Token/导入/合并规则 | 多数逻辑可迁移 | 清除Java工具类依赖或提供等价实现；纯domain与本地文件journal进一步分离 |
| OTP/密码派生/加密 | 原语和格式有规范 | 现用JCE/BC；非JVM端需要经过一致性验证的平台实现 |
| 本地持久化和密钥库 | 平台相关 | 现用java.nio/FileChannel/Android Keystore；需Storage/Crypto/KeyProtection平台端口 |
| UI、相机、剪贴板、生命周期 | Android专属 | 各平台UI与适配器独立实现 |

macOS若采用JVM宿主可复用更多现有核心；若采用原生客户端，同样需要适配器。鸿蒙、小程序的实际运行环境尚未选定，本评审不假定它们支持JVM/KMP/某个密码库。先固定契约，再用目标平台spike验证能力，不提前承诺所有平台直接复用。

建议边界：`wire-contract` → `domain/use-cases` → `client-sdk`，底层注入`CryptoEngine / VaultStorage / SessionStore / KeyProtection / Transport / Clock`；Android作为第一个平台适配器。不要给每个平台强制复制Android文件锁/Activity/SAF设计。后端继续只依赖wire-contract。

## 网页卡片：保留端到端加密，UI自由实现

已确认要求：保留E2EE；云账号存在不是本轮问题；卡片UI可以独立设计。接口应服务各客户端，不输出Android页面或限定网页布局。

现有API具备基础链路：parameters → 密码或邮箱身份认证 → account/keys → sync/head、sync/snapshot → 客户端解包根钥/解密快照 → 本地OTP。邮箱身份单独不能解密，新设备仍需原密码/恢复钥，或另行设计可信设备授权；不能承诺仅登录就恢复解密。CloudRecoveryClient证明了无旧手机密钥读取云内容的实现路径，但恢复专用预览/空库约束不应成为所有客户端的常规读取API。

建议平台无关Client SDK概念接口（不是已实现API）：

```text
authenticate(method) -> IdentitySession
unlockVault(password | recoveryKey | futureTrustedDeviceGrant) -> VaultSession
listTokens(VaultSession, filter) -> TokenSummary[]
observeCode(VaultSession, tokenId) -> { code, validFrom, validUntil, period }
sync(VaultSession) -> SyncState
lock(VaultSession) / revokeDevice(sessionId)
```

`code`只由SDK在客户端计算，绝不由云端明文OTP接口返回。卡片按这些能力自由绘制和复制，无需移动端在线。SDK锁定后清除可见数据、拒绝旧订阅结果；不承诺浏览器字符串能被物理清零。

必须补齐的契约：

1. 现行后端只保存整库密文；普通Web客户端解密后拥有全库内容。若网页卡片是受信任的Xallor整库客户端，可以沿用格式；如果是任意第三方页面/只授权一张卡片，需要隔离运行上下文、独立卡片密钥/加密投影及撤销设计。不能把全库root交给任意卡片JS，也不能只隐藏编辑按钮就称只读授权。
2. 当前SessionReply/SyncPrincipal没有能力scope；root持有者还可以派生managementProof。若需要服务端强制read-only，增加受限会话和端点权限检查；这限制服务写入，不能收回客户端已经解开的种子或阻止其离线取码。全库根钥轮换/已泄露根钥撤销目前未实现。
3. 增加常规只读加密快照reader，与“新库恢复/覆盖预览”分离。初版可以保留整库同步；按令牌加密分片是另一项版本化迁移，不需要为UI自由度立即重写同步。
4. 浏览器需同源代理部署或明确的origin/OPTIONS策略；当前服务无浏览器接入契约。区分会话认证、解密会话、跨站及嵌入边界，不默认增加通配CORS。
5. SyncVersion epoch/revision是JSON Long数值，未定义JS安全整数边界。补十进制字符串或安全数值上界的版本化规则；不能在JS转换时悄悄损失精度。
6. 固定Argon2id 64MiB/3轮密码派生是现行协议，需验证各目标Web/小程序运行时，不能静默降级。现有Python/OpenSSL与Kotlin golden向量应成为所有SDK的一致性门禁；扩展UTF-8、Unicode长度、Base64URL、AAD、数值边界和错误拒绝向量。
7. OpenAPI/JSON Schema描述HTTP，但不足以规定E2EE。一起提供密文、编码、KDF/AAD、同步冲突/清云/幂等、刷新单飞/禁止盲重试的客户端契约。

## 推荐实施顺序

1. **修复而非重构**：F1/F2/F3，补真实负例；检查F4的锁等待并以屏障测试固定所有权规则。
2. **收敛Android状态与生命周期**：typed route、独立Transfer/Import/BackupRecovery协调器、独立AutoSyncScheduler。不要先重写加密/事务格式。
3. **多端协议先行**：语言无关wire+E2EE规范、互操作向量、明确session capability和整库/单卡信任模型。
4. **实现一个Web只读验证客户端**：独立登录/解密/同步/OTP，手机离线仍可取码，验证错误密码、锁定、刷新并发、版本冲突与清云/撤销行为。UI由卡片自行设计。
5. **适配其他平台**：在以上门禁稳定后选择KMP或独立SDK语言实现；依据目标平台实测，不为跨平台预先创建大量空接口和模块。
6. **工具与交付治理**：共用安全生命周期primitive，维护工具入口明确，当前状态单一入口，冻结包不反复改写或为了文档自引用再造final-vN。

已有原生、后端和独立解密基础值得保留，但不能据此宣称macOS/鸿蒙/小程序/Web卡片已经实现或验收。当前只读 JVM reader 与跨平台契约已落在 [`client-sdk-contract.md`](../client-sdk-contract.md)，仍不是网页客户端完成声明。

## 第一阶段实施状态（2026-11-17）

在用户批准重构后，第一阶段已经实施并验证：

- CI：R8 workflow 显式生成 `thirdPartyInventory`；profile-live 固定 Python 3.12 和 hash-pinned process 依赖；新增 workflow prerequisite tests，actionlint 通过。
- 资源所有权：`SecretBytes` 只在复制时持锁，bulk crypto 在锁外执行并清除临时副本；文件锁改为有界进程锁，保留 OS 文件锁和提交 gate。core/model/vault/sync 与 Android 单测/构建通过。
- 同步生命周期：新增 token-scoped `SyncHold`，失败、取消、早拒绝和旧代次完成不会永久暂停后续调度；logout 回调前释放当前 hold；真实加密存储故障注入 Android 测试已加入。
- 二维码：二维码编码独立为可测试组件，按 UTF-8 容量上限拒绝不可扫描内容，URI 仍完整可复制；迁移弹层在后台生成、失败显示可复制 URI，复制取消不会误报错误，Bitmap 生命周期显式回收。API30 architecture suite 已通过3项（长URI回退+两项同步故障恢复）。
- 页面状态：详情令牌/分组在后台删除后显示明确的缺失状态和返回入口；无用的 `importSkipped` 与 `SettingRow` value 参数已移除。

以上是第一阶段当时状态。后续16b8672已实施typed导航，33dc541已抽AutoSync纯策略，aa0d826/822f1cf/68247fe补齐reader/数值/按路径锁治理；详见[续审](2026-11-17-governance-followup.md)和实施计划。完整IO编排、备份/导入协调器及测试资源工具统一继续治理；Web/其他新平台按用户决定延期。后续结果不能继承本阶段旧APK验收。
