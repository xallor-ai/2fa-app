# 工程架构与所有权契约

更新：2026-11-29（跨平台定位链接收紧）；模块图与 Android/JVM 事实仍以 2026-11-19 源码为准。本文依据当前源码说明分层、依赖和资源契约；产品交互以 `outputs/当前产品与UI规范.md` 为准。[当前状态](current-state.md)说明实施范围，[验收矩阵](acceptance.md)及专项保存冻结候选、原始失败与外部限制。本文不是新构建或设备验收；当前维护构建与源码归档见[升级记录](dependency-target-upgrade-2026-11-18.md)及 `deliverables/2026-11-19-dependency-upgrade/`。

## 产品仓库定位

本仓库长期定位为 **跨平台 Authenticator 产品仓**：统一维护产品契约、领域核心、安全与同步协议、服务端，以及（未来）多平台客户端。Android（`app`）是**第一个平台客户端**，不是架构中心；`server` 经产品契约与客户端协作，不并入客户端共享核心。仓库内 `protocol` 模块是契约的 Kotlin/JVM 落点，不等于其他运行时可直接复用该库。

跨平台原则、平台能力语义、禁止事项与阶段划分见 **[architecture/cross-platform-architecture.md](architecture/cross-platform-architecture.md)**。  
模块可移植性审查表：**[architecture/platform-dependency-matrix.md](architecture/platform-dependency-matrix.md)**（`model`/`otp`/`crypto` 已有 Phase 2 证据：[phase2-portability-otp-model-crypto](architecture/phase2-portability-otp-model-crypto.md)；其余模块结论仍待审查）。  
Golden Vectors 落点与缺口：**[architecture/golden-vectors-inventory.md](architecture/golden-vectors-inventory.md)**。

架构定位可以先调整；**不得**在文档中宣称尚未实现的 Web/macOS/小程序客户端、完整 Harmony 客户端或 KMP 式跨语言共享源码已经存在（Harmony 现仅有只读 spike，见 [clients/harmony](../clients/harmony/README.md)）。下表「跨平台层次」是意图分类，不是已验证可移植性，也不替换本文件的生产依赖图。

## 实施范围

- Android使用Kotlin、Compose、单Activity、ViewModel/StateFlow；app和独立驱动device-tests的minSdk30、compileSdk37.0、targetSdk37是构建声明，不等于这些系统均已接受。
- 构建声明固定JDK17、Gradle9.3.1、AGP9.1.1、Kotlin插件2.2.21；Android使用AGP内置Kotlin。版本锁、依赖校验、运行inventory和制品许可分别核对。共享HTTP使用平台感知的OkHttp，Android/JVM分别解析对应制品，不能靠忽略缺失类型绕过平台选择。
- 后端为Kotlin/Ktor与单实例SQLite事务存储，部署使用持久卷；多实例须另行迁移数据库并验证并发，不支持多个实例共享网络SQLite文件。
- OTP、URI/QR解析、保险库和备份加解密全部在客户端完成。服务器不提供明文OTP服务、不持有保险库根钥；相机只本地解析，可选GitHub查询具有独立网络边界。
- target37发布包使用精确NSC显式禁止localhost与其他目标的明文网络，保留系统信任根/CT/ECH默认值；debug仅保留127.0.0.1模拟器例外。实际APK检查与账号测试准入共用资源ID绑定和策略检查，不能以源码XML或manifest文本检查替代。迁移及新包验收见[升级记录](dependency-target-upgrade-2026-11-18.md)。
- Web、macOS、小程序及完整跨平台UI/SDK按用户决定仍为 **deferred**（实现未启动）。现有JVM reader与 Kotlin `core:*` 不代表上述客户端已实现，也不代表已完成 KMP / 跨语言源码共享。
- 鸿蒙：`clients/harmony` 是只读适配验证版（Issue #8）。它**不**复用 Kotlin 模块，而是用 ArkTS 按协议与 Golden Vectors 独立实现 OTP/XALE/账号密钥/云端读取（DevEco 工程，hvigor 不进入 Gradle 模块图，因此 `settings.gradle.kts` 与上方生产依赖图不变）。设备运行未验证，能力边界见 [current-state](current-state.md)。

## 模块与直接生产依赖

下表对应settings注册的16个模块及各自build文件中的直接生产 `project(...)` 依赖，与 `scripts/check-repository.py` 的 `EDGES` 逐项一致。传递依赖不重复列出，测试夹具依赖不计入生产图。跨平台层次归类见 [cross-platform-architecture](architecture/cross-platform-architecture.md)；可移植性结论见 [platform-dependency-matrix](architecture/platform-dependency-matrix.md)。

| 模块 | 直接生产依赖 | 责任与边界 | 跨平台层次（目标） |
|---|---|---|---|
| `core:model` | 无 | 稳定令牌ID、参数、显示元数据与可关闭密钥容器；无Android/网络 | Domain Core |
| `core:otp` | `core:model` | Base32、RFC6238与按传入时间计算OTP；无UI/持久化/系统时钟 | Domain Core |
| `core:import` | `core:model`、`core:otp` | otpauth、Google迁移Protobuf、批次与去重预览；不联网或直接写库 | Import Core |
| `core:crypto` | 无 | 版本化信封、AEAD、密码派生；不静默降级格式 | Security Core |
| `core:vault` | `core:crypto`、`core:model`、`core:otp` | 文档/分组、加密文件事务、原子替换和文件锁；失败不重建空库覆盖旧密文 | Storage Boundary（Domain vs Storage 待审查） |
| `core:backup` | `core:model`、`core:otp`、`core:crypto`、`core:vault`、`core:import` | 独立密码备份、恢复预览、去重和分组映射；不绕过预览覆盖本地库 | Storage Boundary |
| `core:account` | `protocol`、`core:model`、`core:crypto` | 账号密码用途隔离、根钥包装、恢复材料、同步快照加密与本机会话编码；无HTTP | Security Core |
| `core:sync` | `core:vault`、`core:account`、`core:crypto` | journal、三方合并、CAS/幂等队列、tombstone、目录选择和原子恢复；不依赖HTTP实现/UI | Sync Core |
| `core:account-client` | `protocol`、`core:sync` | HTTPS协议适配、可取消请求、AccountSyncRemote、恢复客户端与只读reader；不负责磁盘会话/平台认证 | Client Infrastructure |
| `protocol` | 无 | HTTP DTO、限额、格式/版本和JS安全整数边界；无服务器可读的种子结构 | Product Contract |
| `extension:profile` | 无 | 脱敏查询契约、可取消调度和受限资料补丁；无core/Android/HTTP | Extension |
| `extension:profile-storage` | `extension:profile`、`core:sync` | 宿主生命周期、加密TTL、原子资料补丁；不向适配器暴露密钥 | Extension |
| `provider:github` | `extension:profile` | 固定公开API、ID校验、限流和响应限额；无任意主机/OAuth/直接写库 | Extension |
| `server` | `protocol` | 身份、SMTP、会话、配额、密文CAS/清云和SQLite；生产图不加载客户端明文模型 | Server boundary |
| `app` | `core:model`、`core:otp`、`core:import`、`core:crypto`、`core:vault`、`core:backup`、`core:account`、`core:account-client`、`core:sync`；可选 `extension:profile-storage`、`provider:github` | Android UI、Keystore/认证、相机、SAF、剪贴板及宿主协调；不拼装密码原语 | Platform（首个客户端） |
| `device-tests` | 无 `project(...)` 生产依赖 | 独立UID设备驱动；`targetProjectPath = ":app"` 是测试目标关联，不是生产依赖 | Platform tests |

`profileExtensions=false` 移除app两条可选依赖，使用空适配器与替代宿主，核心功能不应依赖资料扩展。`-PcoreOnly` 排除两个Android模块。server对客户端模块的依赖只用于测试。允许网络的模块限于app、device-tests、core:account-client、provider:github、server；URI/IDN解析不等于网络访问。

静态检查只识别当前支持的Gradle声明和Kotlin import，不能证明反射、外部库内部行为或实际解析图；实际类路径、锁文件、APK/分发内容和许可仍由相应构建/制品门禁验证。

## Android宿主分工

宿主保留一个有效解锁会话和最终提交门禁，协调器分担材料、任务生命周期与单轮IO，不复制主保险库或会话持久化实现。

| 组件 | 当前责任与所有权 |
|---|---|
| `MainActivity` / `AppRoute` | Activity拥有平台launcher与页面效果；AppRoute只表达有限导航状态、未知key回Home及返回规则，不持有密钥/Activity/认证。锁定使临时UI失效；账号内部表单步骤仍由账号控制器管理 |
| `VaultViewModel` | 拥有解锁会话、本地文档/设备密钥、UI状态和认证接线；replaceVault负责选择提交与新会话激活，不把主钥和平台效果下放给材料协调器 |
| `AccountController` | 前台账号操作、账号状态/本机加密记录、网络取消、Worker生命周期、共享operations Mutex、origin绑定、刷新及落盘；不再自行实现后台job/退避循环，只发布当前generation结果 |
| `AutoSyncCoordinator` | owner dispatcher上的job/running/wake/退避/epoch；lazy job先登记再start，旧finally不能清理新job。eligible/capture是同步快照，不重入；不持有账号、根钥、文件或HTTP客户端 |
| `AccountSyncCycle` | 一轮IO：共享Mutex内打开同一个账号Worker、重读磁盘、协调journal绑定、检查pending cloud并运行SyncRunner；不调度下一轮或发布UI。runner使用独立账号/根钥副本，刷新关闭旧worker材料不能关闭该副本 |
| `ImportCoordinator` | 主线程扫描会话、批次、显示字段预览和generation；PreparedImport拥有独立编码副本及确认选择，不拥有解锁保险库。提交时针对当前文档再次预览/去重，不能以扫描时文档直接提交 |
| `BackupRecoveryCoordinator` | 拥有待SAF写出的密文、待读取/解密的文件、解密预览及generation；过期材料当场清零/关闭，copy/take转出独立所有权。不做平台IO、系统认证或当前库替换 |
| `CloudRecoveryController` | 无旧库访问的表单、客户端、预览、取消和generation；提交前核对云端预览仍有效，在IO内部把VaultReplacement交给接收方。Keystore/认证与最终激活仍走VaultViewModel.replaceVault，邮箱身份不替代解密材料 |

前后台账号操作共用Worker与Mutex。refresh轮换先落盘，后续请求失败不能丢失新会话；请求和记录绑定origin及账号scope。SyncHold由当前操作token暂停自动同步，旧完成回调不能释放新hold。launchOwned补齐协程体从未启动的释放路径，线程安全cleanup只释放捕获资源，UI完成仍受主线程/代次门禁约束。

迁移展示由TransferSheet承担；URI/QR编码与Android Bitmap渲染分开，后台生成并处理容量失败，保留完整URI复制。TokenRowProjection在CPU dispatcher准备展示，主线程拥有StateFlow发布权；锁定/文档替换先失效session，旧结果或跨计数窗口结果不能发布，不为异步展示长期复制种子。

## 密钥、文件与恢复契约

- SecretBytes.useBytes只在短锁内检查/复制，回调在锁外运行，临时副本finally清零。close清零原容器并拒绝新借用，不等待已借出的计算，也不能撤回其结果；调用方仍须拦截旧结果发布。副本不得逃逸到block返回后的工作。
- PathLockRegistry按规范化绝对路径登记引用计数，持有者和等待者均保留lease，最后离开才回收；互斥锁不逃逸，不保留历史路径，不让不同路径因哈希碰撞共用锁。OS文件锁仍负责跨进程互斥；真正A→B/B→A嵌套仍需调用方遵守逻辑锁顺序，不宣称消除任意死锁。
- 每库随机数据密钥经Android Keystore包装；应用锁ON采用系统凭据绑定，OFF由用户明确选择。首次创建前缺安全锁屏时引导设置，不静默降级；相机/认证/文件选择器具有显式生命周期。
- core:sync的VaultLocations/VaultReplacement暂存新目录、保留旧密文、重读验证后原子更新选择。损坏选择使用受限RecoveryPoint，激活前重新比较；不能用可读legacy包装或旧偏好降低未知保护策略。云恢复提交完整基线和账号密文，保留用户选定的同步开关。
- 本地事务校验、编码和密文写入成功后原子替换，再发布可见状态；读取损坏、写满、失败或取消不改成空库覆盖。令牌ID稳定，显示名称不是身份；分组删除保留凭据，备份往返保留未知扩展容器。
- 账号密码解包、邮箱会话和保险库解密分离；密码/独立恢复密钥在客户端解包根钥，邮件重置身份不解密旧库，材料全部丢失明确不可恢复。服务器不接收用于解包的原密码或派生根钥；日志和失败信息不输出secret、OTP、完整URI或备份明文。
- 继续使用现有版本化AEAD/AAD及受限KDF参数，不因职责拆分改密文格式或降级。备份使用独立密码，恢复需校验/预览/去重；应用锁ON导出保留新的系统CryptoObject认证。

## 同步与只读客户端能力

SyncRunner只依赖core:sync的传输接口；AccountSyncRemote在HTTP模块适配。加密journal持久化本地变更、CAS基线、未知回执和冲突选择；客户端解密双方后三方合并，不用整库最后写入覆盖。删除保留原10秒撤销窗口，过期形成tombstone，重启和旧设备不能复活已接受删除。

自动同步偏好默认开启，但未登录、未解锁或本地迁移/读取未成功时不运行。关闭取消请求并拒绝过期发布，不能撤销已提交服务器事务；再开启先协调。手动云端操作使用独立加密记录和限定管理hold，未知回执未解决时暂停自动同步。CloudWriteRetry重发原操作而不重新合并；ResetRecovery持久化预览门控，清云后重建必须显式授权，重新登录不复活云副本。清云改变generation/epoch并撤销旧同步授权，旧family/在途旧版本被拒绝；账号注销按用户决定不属首版。

CloudVaultReader是core:account-client中的普通JVM只读参考能力，与含账号解锁/恢复预览的CloudRecoveryClient分工不同：

1. 调用方提供SessionReply与匹配scope的AccountVaultKey，拥有并负责关闭根钥；reader不持久化或关闭该根钥。
2. reader读取head/整库密文snapshot，检查enabled、非confirmation和正revision、snapshot head；客户端解密后再次取head比较，版本未变才在生命周期门禁内发布。
3. close取消在途HTTP、拒绝未发布结果，失败/取消时未转出的文档就地关闭。已发布CloudVaultSnapshot及copyDocument副本各自独立，不随reader关闭失效，调用方必须分别关闭。
4. 没有authorize、PUT、clear方法不等于服务器强制只读或单卡权限；现有session和根钥仍是整库边界。隐藏按钮不能缩小授权；浏览器XSS/内存擦除、同源部署、受限capability和单卡加密投影需未来客户端实际验证。

SyncVersion.epoch/revision限制为JS安全整数 `<= 9007199254740991`；超限需版本化字符串协议，不能静默转换。完整authenticate/unlock/list/observeCode/sync/lock SDK和平台Crypto/Storage/Session/Transport/Clock端口延期，不为未实施客户端造空接口。见[SDK契约](client-sdk-contract.md)与[账号密钥协议](account-key-protocol.md)。

资料扩展只见公开字段与不透明会话代次；宿主在真实manifest锁内比较条目指纹再应用受限补丁。会话HMAC钥不交给适配器，不修改种子、别名或分组；不把它包装成持久化的跨进程逐条修改历史。

## 测试宿主与交付

| 层 | 当前契约 |
|---|---|
| android_test_harness | 普通模块组合专用debug Device、phase barrier、instrumentation、诊断和receipt；并发CLI保留业务/gate，sync/recovery普通import，不动态加载其他CLI当库 |
| 受限Device / AccountDevice | 固定serial和包/路径边界；debug通过base64保字节并核设备SHA，PNG另验magic；selector只读限no_backup/active-vault。独立release驱动只访问自身bridge/evidence，不放宽到生产私有文件 |
| OwnedEmulator / OwnedProcessTree | 根句柄和已观察后代经PID/出生时间确认；root未观察不能认证收尾，emulator要求descendant。tracker失败仍关闭原句柄但不宣称未知后代已清理；不是内核Job/容器隔离 |
| OwnedHostProcess | 对自有instrumentation/helper句柄有界wait/terminate/kill；不从host句柄退出推断guest或后代已退出，guest切点/文件门有独立观察 |
| ReverseLease / IsolatedAdb | 私有ADB不重启用户默认服务；reverse用no-rebind和exact pair读回获取，lost reply保留uncertain且不认领peer，删除后验证消失；可单独断业务端口而保留control。ADB无CAS删除，不宣称未知第三方间绝对独占 |
| BackendFixture | 真实本地CIO/SQLite/SMTP JVM，已观察root可无child；关闭观察树并传递false/remaining/errors。取得空runtime后才删本轮input，拒绝非空目录后不删他人输入；数据库留作本地证据，不混入源码包 |
| 系统/业务门禁 | ANR/crash、PIN/IME恢复、受限fixture、reverse、进程/ADB收尾进入对应receipt；generic/release环境保留host前后只读观察。未知peer不按名称终止；预期强杀不计成功JUnit |

UT保护协议、状态机和所有权；集成层使用真实临时文件、HTTP、SQLite、SMTP；instrumentation操作安装APK。可控切点与实际进程中断分别记账，不冒充自然竞态或断电。静态CI配置、模拟器、本机fixture和发布授权各有边界。

## 证据索引与后续范围

| 契约 | 可重复入口与证据 |
|---|---|
| 16模块依赖/离线与平台边界 | scripts/check-repository.py的EDGES/check_structure与模块build声明；实际运行图另核inventory/制品 |
| 导航、单飞/代次、材料与取消 | AppRouteTest、AutoSyncCoordinatorTest、AccountSyncCycleTest、SyncHoldTest、ImportCoordinatorTest、BackupRecoveryCoordinatorTest、OwnedWorkTest；[自动同步治理](reviews/2026-11-17-auto-sync-governance.md)、[治理续审](reviews/2026-11-17-governance-followup.md) |
| reader、短锁借用、活跃路径锁 | account-client的reader回归、core:model/SecretTest、core:vault/PathLockRegistryTest；[SDK契约](client-sdk-contract.md)及[治理计划](superpowers/plans/2026-11-17-client-architecture-refactor.md) |
| 真实并发、上传晚ACK强杀、新PID重放和恢复选择切点 | [资源闭合审查](reviews/2026-11-18-resource-governance-closure.md)、[云恢复24组合](reviews/2026-11-18-cloud-recovery-matrix.md)、[同步进程中断](android-sync-process-death.md)；各自绑定源码/包与有效切点，不再一概列为未验 |
| release账号/管理及平台边界 | [完整账号矩阵](release-account-full.md)、[管理专项](superpowers/plans/2026-11-16-r8-cloud-management.md)、[验收矩阵](acceptance.md)；早期失败、API35/36系统拒绝和公共GitHub403保留 |
| 源码/制品/独立目录交付 | [11-18冻结交付](source-handoff-2026-11-18.md)及其外部MANIFEST；绑定原提交，不自动吸收后续文档/lint变更，不将新APK继承旧设备结果 |

旧候选计数和过程不在本文重复，历史细节由专项与[进度记录](progress.md)保留。已接受的Debug/API30/公开fixture范围不扩大为全部锁组合、高OS、真机/生物识别/物理相机、公网SMTP/TLS、性能、远端CI或正式签名/商店发布。完整跨平台SDK/UI、受限session和单卡投影仍按用户决定延期；跨平台**文档与可移植性准备**见 [cross-platform-architecture](architecture/cross-platform-architecture.md)，不等于客户端已交付。
