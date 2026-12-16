# 当前工程状态

## 当前治理检查点（2026-11-19）

维护升级（2026-11-19）：原先保留的14条依赖/target提示已实际升级，Debug/Release lint均0错误0警告；源码语义例外仍仅限必须观察commit结果的剪贴板函数。JUnit6统一、两套依赖锁/校验/许可、target37网络配置及APK准入已更新，详细变更和新包验证范围见[升级记录](dependency-target-upgrade-2026-11-18.md)。API30离线本地、API37完整本地/平台策略/自动同步、原期限系统锁及恢复强杀已有分阶段通过；R8在API37的独立UID本地、应用锁、受保护备份及API30旧凭据界面分支已通过；不能继承旧包全部历史矩阵或称正式发布完成。本次源码归档属于维护增量，不冒称新的独立解压重建。架构总览按当前16模块、后台协调与密钥/测试资源所有权维护。旧ed8685f及e6196fc归档不改写。

源码交付、冻结提交与独立解压构建结果：11-18冻结包从[11-18交付入口](source-handoff-2026-11-18.md)读取，当前维护源码归档从[2026-11-19升级记录](dependency-target-upgrade-2026-11-18.md)及 `deliverables/2026-11-19-dependency-upgrade/MANIFEST.json` 读取；下面11-16及更早内容均为对应日期的历史候选，不表示当前未完成项。

治理以[架构治理计划](superpowers/plans/2026-11-17-client-architecture-refactor.md)逐项跟踪。E2EE、密文格式、令牌稳定 ID、幂等与取消/提交门禁保留；Web/macOS/小程序和完整多端 UI/SDK 按用户决定仍为 **deferred（实现未启动）**；鸿蒙已由 [Issue #8](https://github.com/xallor-ai/2fa-app/issues/8) 启动**适配验证版（spike）**，范围与证据边界见下节「鸿蒙适配验证版」，它不是完整客户端，iOS 不在范围内。

## 鸿蒙适配验证版（2026-12-17，`clients/harmony`）

这是 Phase 4 的最小 spike：**只读**云端保险库（密码登录 → 客户端解密 → 本地计算 TOTP），不写云端，不做注册/改密/恢复密钥登录/同步写入。工程可被 DevEco Studio 作为 HarmonyOS 工程打开；构建与使用说明见 [clients/harmony/README.md](../clients/harmony/README.md)。

| 能力 | 状态 | 证据 |
|---|---|---|
| ArkTS 可移植核心：SHA-1/256/512、HMAC、HKDF、PBKDF2、AES-256-GCM、scrypt、BLAKE2b、Argon2id、XALE 信封、账号密钥协议、同步文档解析/编码、`CloudVaultReader`、RFC 6238 TOTP、严格 Base32 | **已实现并验证**（Node 24 下 39 项测试，不涉及设备） | `clients/harmony/core/test/*.test.ts`；与 `node:crypto` 逐字节对照；复现 `account-key-v1.json`（含 Argon2id、两种解封、管理证明、快照逐字节重封） |
| 跨端 Golden Vectors：TOTP 54 例、XALE raw/password/拒绝例 | **已加入并双重验证** | `protocol/vectors/{otp,crypto}/`，由独立 Python 重算（`scripts/harmony-vectors.py`：`hmac`/`hashlib.scrypt` + 固定版本 `cryptography` 的 AES-GCM，依赖见 `scripts/requirements-crypto.txt`）与 ArkTS 核心同时通过 |
| DevEco 工程（`entry` HAP + `core` HAR）、hvigor 6 / SDK API 26.0.1 | **已构建**：`assembleHap`（debug/release）与 `assembleHar` 成功 | 本机 `hvigorw` 构建输出；HAP 未签名 |
| 平台适配：HUKS 密封（KeyProtection）、原子文件存储（VaultStorage）、HTTPS Transport（`@ohos.net.http`）、剪贴板（仅本机 + 到期条件清除）、系统 PIN/生物识别（UserPresence）、taskpool 上的 Argon2id、前后台锁定 | **仅编译通过，未在设备上运行** | 同上；应用内「设备自检」按钮在真机/模拟器上核对 RFC 6238 向量、Argon2id 账号向量、HUKS 往返与篡改拒绝、原子文件存储 |

明确**未验证/未完成**：真机或模拟器运行（本机未安装系统镜像）；HUKS AES-GCM 的 tag 约定、剪贴板清除与系统认证流程均需设备自检确认；`@ohos.net.http` 的 `maxRedirects` 自 API 23 起生效，更低系统可能跟随重定向；无窗口防截屏、无 cryptoFramework 加速（核心使用可移植实现，Argon2id 64 MiB 在设备上的耗时未知）；无 ArkTS 侧单元测试（ohpm 的 hypium 需联网）；未签名、未上架。正式客户端能力（写入、同步、导入导出、注册与恢复）仍是 Phase 5。

跨平台**仓库定位与治理准备**（仅文档：原则、模块层次、依赖审查表、Golden Vectors 清单；不搬迁目录、不引入 KMP；其后的 Harmony spike 见上节）见 [cross-platform-architecture](architecture/cross-platform-architecture.md)、[platform-dependency-matrix](architecture/platform-dependency-matrix.md)、[golden-vectors-inventory](architecture/golden-vectors-inventory.md)。`model`/`otp`/`crypto` 最小可移植性评估见 [phase2-portability-otp-model-crypto](architecture/phase2-portability-otp-model-crypto.md)：语义可跨端对齐，当前 Kotlin/JVM 源码不可直接非 JVM 复用；不改变「多端客户端尚未实现」的事实。

测试资源修复与有限闭合清单见[11-18 资源审查](reviews/2026-11-18-resource-governance-closure.md)：普通 Device harness 已从并发 CLI 提取，sync/recovery 普通导入；通用 AVD runner 复用 OwnedEmulator；debug 与独立 release driver 共用 ReverseLease。后端异常清理、false tree 回执传播、root 身份前置、拒绝非空 runtime 后保留他人输入，以及 release 三处有界异常升级均有负向 UT。资源候选 `9901419` 已通过独立全量302项与 sync-crash（88.64s）/双AVD cloud-reset（343.06s）。最终 `67148a5` 仅移除重复日志句柄，再次独立全量302项（301通过/1主机symlink权限skip）及 sync-crash（96.41s）退出0；共享资源与 cloud-reset 源码未变。原始业务/清理回执核验通过，本次有限测试资源治理清单已闭合。

云恢复 [24/24 组合矩阵](reviews/2026-11-18-cloud-recovery-matrix.md)已闭合：恢复方式 × 同步开关 × legacy/damaged/missing × before/after。主窗口执行 15 组，独立窗口逐项核验原始产物并重新执行其余 9 组；固定 Debug/API30/本地 CIO、SQLite、SMTP 和 APK 哈希。较早 after-01/02 失败、backend root-only 假阴性及其他拒绝目录全部保留。

其他设备证据保持各自冻结范围：顺序双 AVD 五阶段、同时在线 edit-delete、删除在途 before-lock/after-lock、同步晚 ACK 重放、backup before/after 和迁移后的 legacy/after 恢复均已通过；共享 owner 的 generic before-lock、sync-crash、backup-after 有实际重跑记录。profile-lock-03 因公共 GitHub 403 导致业务 barrier 超时，清理通过；不计作业务验收。

Android 与 SDK 的已完成治理：typed 导航；AccountController/AutoSyncCoordinator/AccountSyncCycle 分离；Import/Backup 材料协调器与 launchOwned；reader close/copy/取消/发布门禁；wire 的 JS 安全整数；活跃路径引用计数锁；SecretBytes 短临界区借用。独立 vault/account-client/protocol 共 67 项强制重跑通过；App 双变体各 104 项以及 auto-sync/account-ui/architecture/lock-sync 12 项的较早冻结证据见[自动同步治理](reviews/2026-11-17-auto-sync-governance.md)与[续审](reviews/2026-11-17-governance-followup.md)。材料协调器的 local18/architecture3/key-recovery3 共 24 项设备回归仍按 ec2d7a90/3c097a96 候选分账。

当前工具重构不证明真机、生物识别、高 OS、公网 SMTP/TLS、远端 CI 或正式发布；这些验收边界与后续新特性不混入局部通过结果。详细阶段历史保留在[11-17 资源治理](reviews/2026-11-17-test-resource-governance.md)。

## 冻结设备候选及历史专项（2026-11-16）

2026-11-16最新：同9e5产品/ff0生产分发、新f89d独立驱动在干净AOSP30 AVD完成full-03全部12业务native+4环境控制，退出0、cleanup=[]；真实SMTP/三种空安装恢复/独立云解密与JVM重启/同包证书负例与正常重试/host精确响应控制/四取消窗口全部通过。26次系统启动均Status:ok；不证明旧timeout唯一根因已解决。当前工程脚本262项261pass/1权限skip，独立只读复核无阻断发现，CI只static。旧失败与下方历史结果各保留原范围，详见[本轮完整扩展矩阵](release-account-full.md)。

第一阶段整改后的多端基础：`CloudVaultReader` 在 JVM 侧读取稳定的整库密文快照并二次校验 head，仍由客户端根钥解密；跨平台契约见 `docs/client-sdk-contract.md`。Web、macOS、小程序尚未实现；鸿蒙只有只读 spike（见上文「鸿蒙适配验证版」）。

wire contract 补充治理：`SyncVersion` epoch/revision 限制在9007199254740991以内，新增 protocol/account-client 边界测试，防止JS Number精度丢失；完整跨语言schema与客户端SDK仍待实现。

API30 收尾治理后 network-03 已通过；平台网络策略、System health、进程树和宿主后验均通过，关闭等待窗口为35秒，外层75.22秒。它只验证平台明文策略，不扩大到账号服务或公网TLS。

同一收尾逻辑下 local-01 通过18项（17主流程+1隐私诊断），冷启动恢复通过，覆盖真实Keystore/OTP/分组/搜索/SAF备份/剪贴板/删除撤销；绑定debug APK c51c47ac…和androidTest 27ca05fb…，不覆盖后端、真机、物理相机或生物识别。

backup-invalid-01 同一 API30 AVD 通过，真实 SAF 对篡改 tag、截断、未知 envelope 和已认证未知版本拒绝，原有密文/保险库保持，正常控制恢复和冷启动通过；不覆盖写满、断电、其他 Provider 或真机。

release-lock-01 同一 API30 AVD 通过，绑定9e5 release APK，覆盖真实系统 PIN 错误/取消、前后台、冷启动和关闭应用锁后的持久策略；不覆盖生物识别、真机或高版本系统。

release-backup-01 同一 API30 AVD 通过，绑定9e5 release APK，覆盖真实 SAF 导出、外部 UID 读取、独立 OpenSSL/scrypt/AES-GCM 校验、错误密码/取消/重复恢复、删除冷缺失和恢复冷 OTP/URI/图标/分组；不覆盖物理设备、断电或其他 Provider。

about-01 同一 API30 AVD 通过，覆盖关于应用、许可、联系作者、邮箱复制/无处理器路由、社区/MediaStore QR、返回导航和冷启动；真实邮件投递、商店评价与社区加入仍未接外部服务验收。

manual-01 同一 API30 AVD 通过，覆盖高级手动录入、参数校验、重置/折叠、加密保存和冷进程参数恢复；不覆盖后端、真机、相机或生物识别。

brand-01 同一 API30 AVD 通过，覆盖13个浅深色品牌资源、手动选择/编辑/取消/自动、字母筛选、重命名保存和加密重开；不覆盖商店品牌审核、真机主题或完整无障碍。

groups-02 同一 API30 AVD 通过，覆盖分组创建/重命名/重复拒绝、详情账号编辑、模糊搜索、删除分组保留凭据和冷启动恢复；groups-01 首轮在 URI 输入控件初始化时序处失败，系统健康/宿主收尾仍通过，原始失败保留。

后端 fresh `:server:test` 已通过51项、0失败/错误/跳过，2分36秒；包含安装分发目录加载、真实CIO/SQLite/SMTP、运维备份/恢复和迁移过程测试。此前失败源于 `dev.ps1` 将 TEMP 指向工作树 `.tools` junction，运维入口按设计拒绝链接祖先；已改用非链接 `.task-temp` 并加入忽略规则。

## 最新取消专项（2026-11-16）

同9e5产品/ff0生产分发，新7a0驱动的cancel-targeted-01实际5业务native（基础+4取消）/4环境控制通过。Back20.284、切B20.671、同步OFF本地编辑并退出25.490、Home应用锁ON/真实SettingsPIN56.136秒；B不同seed数据/OTP先于A回复release，冷PID/B-only保持；退出保留localalias/OTP和同步OFF；Home错/取消/冷PIN拒绝后合法重试可用。两个真实账号云密文/version未变、0PUT，native/hostSMTP各1，所有PIN/IME/进程/SDK清理过。247工程246过/1权限skip；CI只static。完整扩展回归cancel-final-01在邮箱＋密码恢复冷启动系统timeout（12934ms）已拒绝，根因未证明，专项成功不覆盖该失败，也不继承旧driver恢复/TLS。源冻结后仅修父report.scope元数据标签，rawreport保留，见[具体证据与边界](release-account-cancel.md)。

## 当前 Android 与测试候选（2026-11-15）

同包TLS与响应控制：9e5产品/ff0生产分发，新4c54驱动最终8业务native（基础+3恢复+2证书负例/2正常重试）、4环境控制及host标记响应暂停/原字节/云解密通过，全收尾/SDK/host后验通过。wrong-SAN实际握手1/alert0、unknown issuer证书alert1，两者HTTP0；同安装freshPID validretry各7个HTTP完整回复。236工程235过/1权限skip，CI仅static。ClientHello只作为受控前后对照的连接观测，不单独证明具体异常；host hold不等同App取消/身份隔离。精确边界、失败和版本分账见[专项](release-account-tls.md)。

R8恢复专项：同9e5产品/ff0生产分发，新c4a20独立驱动，基础注册51.168秒及空安装密码34.974、邮箱＋密码51.293、邮箱＋恢复密钥28.341秒共4项真实业务native通过，4环境控制另计。3实际邮件/严格桥，三次初始空/未登录、负例与不同PID独立OTP；host独立解密实际云密文，JVM26180→32848旧/新密码会话同密文/版本读回，每种恢复后再独立核云内容。全收尾/SDK后验通过，工程224中223过/1权限skip，CI两标志接入/static通过。仅API30、AppLock OFF/defaultSync ON、公开单令牌无分组，不继承到同步OFF/并发/清云/晚身份/产品TLS负例或新包锁备份；Linux/远端未跑。见[恢复专项](release-account-recovery.md)。

此前正式CLI基线（新恢复矩阵见上段）：本机 Windows/API30 实跑：`native-03` 同一9e5…产品/267436…驱动/ff0…生产分发，真实SMTP注册→默认同步→云行→冷PID2475→2679/独立OTP→密码登录，1项48.558秒；4项TLS环境控制另计。完整收尾、PID/创建时间跟踪、宿主可见进程与OS监听表后验、原SDK摘要均通过。工程220项中219通过/1宿主权限skip；独立静态审查本轮P2已关，未新增明确P0–P2。新CI job和actionlint已接，Linux/远端未执行；仍仅1种业务路径，不能扩大为完整R8矩阵。入口、严格失败码及可复现条件见[runbook](release-account-cli.md)。

此前原型检查点：隔离分支的新R8账号测试候选9e5e7f…配置本地HTTPS端点，真实生产ff0 JVM/SQLite/SMTP链路下，同一AppLock OFF流程两次通过（28.984/38.334秒），仅1个独特业务切片。App两变体各69、宿主196通过/1权限跳过属于该检查点。未读产品私有文件、未加产品信任后门；根CA仅测试环境引导，业务ADB2000。旧e07本地六项不继承到9e；邮箱恢复/新设备/晚响应等矩阵仍待完成，见[原型检查点](release-account-validation.md)。字节完整性问题保留原目录哈希并已修复，见[Git checkout](checkout-integrity.md)。

测试工程跟进：IME恢复新增固定窗口离散采样、guest sync及最终读回；172项工程通过/1权限跳过。相同e07产品/5e98驱动的真实系统锁用例通过，之后冷读0、外层原1恢复后再次冷读1；原即时恢复也有成功对照，旧差异唯一根因未确认，不承诺任意设备耐久性。新增PIN前无凭据唤醒前置，原系统锁屏失败保留；新runner仅锁用例实跑。见[恢复对照](android-ime-persistence.md)。正式包账号网络仍未验收，按[具体计划](superpowers/plans/2026-11-14-r8-account-network.md)先验证测试镜像默认TLS信任，设计文档不算实施结果。

R8临时测试签名 `e07b6d92…` 修复恢复时过早请求系统认证的问题。API30/36各三项本地/真实系统PIN/独立备份定向回归通过，debug/release各69项、工程168通过/1权限跳过、lint0错误/18警告；两个驱动逐项绑定。原默认IME失败、API30 DocumentsUI崩溃及历史API35/host GPU失败保留；IME结束即时读回已验，跨重启恢复出现差异仍待诊断。完整R8账号/恢复、真机与其他验收未闭合，见[前台认证与精确结果](android-api36-entry-auth.md)。后端沿用ff0efabe…及原51项范围。账号注销仍为后续功能，公网SMTP按用户要求暂缓。

## 既往候选与专项记录

下方候选摘要及计数属于各自历史产物，不能继承为当前APK的完整验收；当前新包以首节及专项原始证据为准。

反代部署补充（2026-11-14）：新增精确TCP代理名单与单值X-Real-IP，仅显式启用后用于独立客户端IP配额；默认/非名单忽略伪造头。真实两个源绑定客户端→本地代理→生产分发JVM的复现与修复通过；回归还定位并消除Message-ID与EHLO隐式本机反向DNS等待，未放宽SMTP超时/容量。完整server51项通过，新后端ZIP独立交付，见[代理身份与邮件](proxy-client-address.md)。非NGINX/公网SMTP或App/R8验收。

选择记录云恢复补充（2026-11-13）：同6c65f9…产品/bd7989…测试包，legacy/damaged/missing×密码/邮箱恢复密钥×同步开关×提交前后24组合通过，另标准云恢复2项和默认备份冷1项通过。共27成功JUnit/25有效切点中断，保留2次拒绝与1次未完成boot；指定旧密文保持、可读旧root/prior不被选用。见[选择记录专项](android-cloud-selector-cut.md)，完整T02及R8/公网/高OS/真机未闭合。

云恢复身份方式补充：同6c65f9…Debug产品/新934515…测试包，API30 SwiftShader的密码与邮箱＋恢复密钥×同步开/关×提交前/后八项全部通过，8次预期中断与8个冷JUnit分别记账；当前包标准云恢复两项亦通过，含非法格式恢复密钥/错误验证码、取消/Home/重建及不同PID继续同步。另默认备份控制首轮截止拒绝保留，补时间观测后按原期限通过；阶段共11个通过JUnit、9次已证实切点中断，不相互覆盖。产品逻辑未改，host GPU P2、公网与完整R8网络仍未验，见[身份方式与中断](android-cloud-email-cut.md)。

后端并发补充：安装分发生产JVM的本地48密码请求预算/另账号包隔离、128健康请求IP预算及两条真实SMTP DATA占满后第三拒绝与容量恢复已验证，重启保留原窗口预算；完整server43项通过。仅本地短突发，不是公网压力/SLO或独立KDF峰值测量。用户确认第一版暂不加账号注销，产品规范v0.38/架构已将其列未来；未新增入口。见[准入验证](server-admission-validation.md)。host GL P2仍未关闭。

R8备份补充：同8a5237…产品/新228ebf…独立UID驱动在API30 **SwiftShader** 下完成应用锁ON真实SAF导出/独立文件解密、删除冷空、错误密码/取消预览/重复拒绝及恢复冷OTP/完整迁移参数，1项通过。158工程脚本通过/1权限跳过。**host配置出现RenderThread GL错误native crash，P2未关闭**；软件结果不抹去该拒绝。原生及独立文件、依赖固定与资源治理边界见[正式构建备份](release-backup-validation.md)，完整release/硬件兼容性仍未验收。

R8应用锁补充：同一产品8a5237…/新独立UID驱动3d2a8d…在API30实际开启应用锁、错误/取消认证拒绝、迁移预览清除、冷PID PIN与取消关闭后的第三PID持久保护1项通过；原OFF URI/PNG自动授权与冷启动1项同包回归通过。152项工程脚本通过/1权限跳过，RL1测试缺口已修；不读取生产私有文件。见[正式构建应用锁验证](release-lock-validation.md)，完整release网络/恢复、高版本与真机仍待验。

后端运维补充：分发包新增ops备份入口、集合锁与显式保留策略。本地生产JVM在线WAL备份/恢复、同步密文实解、旧凭据拒绝、错误秘密不触发保留删除，以及v1结构夹具启动迁移已通过；完整server40项、工程脚本147项通过/1项因权限跳过。新入口不安装调度器、不加密介质或独立备份秘密，不是公网部署/真实邮件/历史版本回滚验收。见[运维说明及实测](server-operations.md)。

无锁屏恢复补充：产品6c65f9…未改，测试faa498…在API30真实Settings创建PIN、同一恢复Activity返回、SAF恢复及不同PID完整读回2项通过；原恢复3项同包回归通过。138项工程测试/CI语法通过，测试PIN与原锁屏状态均清理恢复。新流程前置含受控API拒绝断言，不宣称全程UI-only；见[设置PIN返回专项](android-recovery-pin-setup.md)。T10写满/断电及其他设备组合仍待验。

备份错误路径补充：产品6c65f9…未改，新增测试dc8026…在API30通过四类损坏文件真实SAF拒绝、原密文及完整内容不变、正常控制合并和不同PID冷UI恢复。130项工程测试/CI语法通过；限定审查两项测试缺口已修，不代表写满/断电、其他Provider、锁下完整恢复或T10全部通过。见[损坏备份界面](android-invalid-backup.md)。

API35补充：相同R8产品8a5237…/驱动ba7c26…在新Google APIs35 revision9专用模拟器共四轮均未获整体验收。两轮各1项native/JUnit完成，但被当前GMS/Messaging ANR拒绝；其余为磁盘启动失败和SystemUI启动健康拒绝。已停止该环境重复尝试，不将API30结果继承到高版本；实际配置、失败与限定独立复核见[API35诊断](android-api35-current.md)。

最新R8补充：8a5237…在API30真实界面完成独立UID URI/PNG自动授权接收、720px图片解码、只读权限、冷进程及删除撤销1项通过。严格构建、release65项/工程125项/lint和实际包检查通过；应用锁OFF、无正式账号origin。新包另交付，不改写旧R8包；见[发布验证](release-validation.md)。

UI补充：修复迁移弹层半展开导致短屏二维码裁切；同包480/800dp高度共24项真实矩阵通过，首次QR从实际截图解码、登录/注册布局、复制与返回可达。只验公开夹具、应用锁OFF，不是账号业务/TalkBack/物理相机验收。当前Debug为6c65f9…；已另构建含修复的R8临时签名8a5237…并通过真实界面跨UID URI/PNG传递与冷启动，旧c4879f…包保留原范围；完整release账号/恢复/系统认证仍待验。见[布局记录](android-layout.md)。

2026-11-12验证约束：用户已有公网账号/SMTP环境，本阶段按要求暂缓实测；暂无ADB真机，继续模拟器验证。暂缓项保留为未验收，不视为环境不存在，也不暂停其余开发。

依赖治理补充：双变体共40份严格版本锁及Gradle SHA256清单已接通；普通严格构建、移除扩展/纯JVM图与实际篡改/偏离版本拒绝分别验证。源码基线分支为 `codex/xallor-governance`，精确提交/结果见本阶段记录；没有remote，不推送。首次摘要的信任边界与未执行的远端CI见[依赖治理](dependency-integrity.md)。

最新交付验证：681文件源码包在第二个独立目录禁用构建/配置缓存，核心14模块361项及覆盖率门禁、App debug/release各65项、R8/lint通过；临时签名release在API30独立UID本地界面/冷进程1项通过，未读生产私有文件。首轮长路径门禁失败已修且保留，112项工程测试通过。源码目录复用同一宿主/工具/下载缓存，不是新机。release账号origin未配置，完整网络/锁/恢复、真机及正式发布仍待验；见[源码与R8记录](independent-source-build.md)。

历史说明（截至2026-11-13）：该阶段完整 Android 与后端目标尚未整体验收、公开部署或发布。产品交互以 `outputs/当前产品与UI规范.md` 为准。本段保留当时决策状态，当前结论以上方11-18检查点为准；详细历史见[实施日志](progress.md)，逐需求证据见[验收矩阵](acceptance.md)。

## 历史实现与验证边界（截至11月13日）

| 范围 | 已实现及实际证据 | 仍需完成 |
|---|---|---|
| 本地令牌 | 原生Compose、OTP、扫码/手动、Google格式解析、分组/搜索、图标、编辑/删除撤销、URI/QR、本地加密；API30本地17业务+1隐私诊断/冷启动有指定候选实测 | 官方Google物理多码、更多系统/厂商、真机完整回归 |
| 应用锁与恢复 | Keystore、系统PIN、独立备份和密码/邮箱恢复密钥云恢复；锁下旧撤销拒绝、原期限内解锁撤销、删除在途锁定/强杀、选择损坏/缺失及密码云恢复切换中断有专项 | 生物识别、凭据变化、更多恢复在途/系统组合、磁盘写满与断电 |
| 账号与同步 | 真实CIO/SQLite/测试SMTP、会话与加密快照、冲突、清云代次；双AVD同时在线冲突/旧端拒绝、上传回执前强杀有专项 | 公网账号TLS业务、实际邮件送达、压力、安全复核、完整release网络/锁组合 |
| 可选资料hook | GitHub公开查询/稳定ID、加密缓存/本地TTL、可移除构建；响应已到但写回等待时Home锁定、新扫码、真实加密同步及新PID读取已验 | 响应本身锁后到达、退出/身份切换、真实改名及双Android资料刷新 |
| 构建与交付 | 16个模块、Wrapper、单测/覆盖率/签名发现门禁、设备驱动、CI配置、源码白名单与哈希归档 | 当前候选完整release、新机器构建、远端CI执行、依赖后续来源审查、正式签名与上线条件 |

证据属于其记录的APK、测试包、脚本与设备条件；表格不把不同历史候选合并为同一个完整通过版本。API30通过不代表高版本或真机通过；构建、静态检查、单测、真实服务集成与设备验收分别记账。

## 既往治理候选

本轮资料/网络治理详见[专项](android-profile-lock.md)与 `evidence/profile-lock-late-2026-11-12/`：

- 真实TLS连接回收暴露两处主线程异常，GitHubTransport/AccountClient均已修复，真实失败对照保留。接收门同步关闭，网络池与执行器后台释放；不宣称关闭返回即全部资源终止。
- App显式声明自身所需协程1.11.0，修复移除可选扩展后编译失效；默认图此前已使用该版本。无扩展APK的DEX检查和实际离线本地回归通过。
- 默认修复候选c964d0…/测试8b2c3f…五组设备回归通过。显式依赖后的恢复构建生成不同DEX的f46142…/测试7523a9…，该产物的五组独立回归也已通过；精确摘要和时间见专项，未借用旧包结果。
- 独立对抗性窗口已实际工作；本轮明文夹具异常清理缺口PL1已修，限定复核无确认新增P0–P2。它不是全仓无缺陷证明或安全认证。
- 当前入口已收敛，详细旧状态保留在历史日志/专项和本阶段治理快照，避免状态表与历史候选混淆。

此前重要修复保留独立证据：[双索引缺失拒绝](governance.md)、[文本剪贴板返回补清理](text-clipboard-lifetime.md)、[删除提交边界强杀](android-delete-commit-cut.md)。不保证后台/进程停止时文本准时清理，也不把force-stop等同断电。

## 历史阶段执行顺序

1. 本轮默认产物五组设备回归和无扩展离线回归已完成；源文件/产物/报告关联见本阶段candidate与verification，失败与旧候选保留。
2. 推进稳定候选完整release、源码独立目录构建及实际可执行CI门禁（T03/T11）。没有远端，不虚构远端CI成功。
3. 按[后续清单](closeout-todo.md)补剩余锁/恢复/双端组合，以及高版本、真机、性能、无障碍、外网邮件和运维演练。公开上线/商店发布另需授权。

本阶段按源码白名单建立本地Git基线，分支 `codex/xallor-governance`；具体提交以 `evidence/dependency-integrity-2026-11-12/git-baseline.json` 为准。没有remote，未推送。源码、运行数据、原始测试证据和历史交付分别管理。[治理规则](governance.md)与[源码交付](source-handoff.md)说明检查范围。

## 历史交付与阅读入口

11-03内测包固定在 `deliverables/2026-11-03-internal/`，未随开发改写；其APK为8d2703…，见[历史交付](internal-delivery.md)。11-11治理开始时600个源码/设计文件与历史源码包一致，后续改动不借用历史包完整验收。

- 产品与结构：[产品规范](../outputs/当前产品与UI规范.md)、[架构](architecture.md)。
- 验收与执行：[验收矩阵](acceptance.md)、[Android测试](android-testing.md)、[待办](closeout-todo.md)。
- 交付与运维：[发布构建](release-validation.md)、[源码](source-handoff.md)、[服务端](server-account.md)。
- 详细过程：[治理记录](governance.md)、[时间日志](progress.md)、各功能专项。

## 独立源码目录构建补充

实际从冻结ZIP解压后，JUnit发现门禁遇到Windows长路径读取失败，已修复扫描根并补正/负工程用例；没有跳过类或降低门禁。首轮构建失败不计通过，修复后的完整构建继续，见[记录](independent-source-build.md)。资料阶段冻结清单漏两份原始JUnit指纹已按ADDENDUM-01修订，原清单保留。

管理专项早期失败（management-01/02）：分别在菜单定位与grouped阶段失败，未执行后续管理stage；原报告false/exit1及cleanup/SDK/host后验保留。该段不表示最终仍未接受，后续management-12的接受范围见下一段。管理计划见[管理计划](superpowers/plans/2026-11-16-r8-cloud-management.md)。

管理专项最终 management-12 已接受：同9e5产品/ff0服务、新f89d独立驱动，9个真实stage和4项TLS环境控制通过，原生57.768秒、report.passed=true、cleanup=[]。实测2令牌/Release分组、syncOFF零PUT、云编辑revision6、删除tombstone revision7、清空generation变化/epoch+1/revision0/null/confirmation、旧family read/旧prepared write/旧授权/新family隐式重建均拒绝；重登录和冷启动不重建云副本，本地分组/两OTP保持。management-01..11失败证据继续保留。

9e5e7f实际发布包本地回归补齐：在专用AOSP30/SwiftShader上release 35.23秒、release-lock 52.97秒、release-backup 99.09秒均通过，均绑定当前f89d驱动；release冷启动/独立剪贴板，应用锁真实PIN错误/取消/冷PID与PIN清理，SAF加密备份/独立OpenSSL+scrypt/AES-GCM oracle/错误密码/取消/恢复冷OTP均通过。每轮产品/driver卸载和系统状态清理成功。此前旧e07结果不继承，本段只针对9e5。

为复核 cancel-final-01 的系统启动超时，独立驱动 ReleaseUiDriver.start 增加有限5秒 timeout后观察同一前台App诊断：仅已有产品PID且当前包仍是产品才继续，不重启、不修改产品/网络超时；否则仍失败。新driver完整扩展重跑随后在前置阶段RuntimeError拒绝，未产生业务结论；原始timeout失败继续保留。

API30 about基础套件已在新隔离xallor_ui_api30 AVD通过：硬件键盘关闭，7个instrumentation、about/privacy/license/community/MediaStore、rapid IME隐藏边界和冷启动恢复全过，67.59s；APK SHA app-debug c51c47ac…/androidTest 27ca05fb…，系统健康/ADB/清理通过。旧tls AVD因硬件键盘前置导致的失败已单独保留，不覆盖本轮。

API30隔离UI AVD补充：groups suite真实分组创建/重命名/重复拒绝、详情账号编辑、模糊搜索、分组删除保留令牌和冷启动恢复1/1通过，60.34s；debug APK SHA c51c47ac…/androidTest 27ca05fb…，系统健康/ADB/清理通过。about suite同一新AVD 7/7、coldStartRestored通过。仅本地UI，不扩大到后端/双设备/真机。

API30隔离UI AVD网络策略补充：network suite 1/1通过，2.77s；实际安装debug APK验证Android HTTP platform的明文拒绝/loopback策略，系统健康、ADB、清理通过。不代表账号服务TLS/后端或release网络验收。

API30隔离UI AVD local suite补充：18项（17主流程+1隐私诊断）全部通过，223.89s，coldStartRestored=true；覆盖本地APK/Keystore/OTP/分组/搜索/SAF备份/剪贴板/删除撤销/错误密码/重复恢复和隐私诊断。debug APK SHA c51c47ac…/androidTest 27ca05fb…，系统健康/ADB/清理通过；不覆盖后端、Google官方导出、真机/物理相机/生物识别。

生产服务模块补充验证：2026-11-16严格依赖 `:server:test` 成功，51 tests、0 failures/errors/skips，Gradle构建2分02秒；不代表公网部署、SMTP投递或远端CI。

API30布局矩阵补充：新xallor_ui_api30 AVD layout suite 10/10组合通过（360/390/412宽度×light/dark×1.0/2.0，约787s），系统健康/ADB/清理通过；不覆盖TalkBack、横屏、真机帧性能或完整无障碍矩阵。

API30品牌资源回归补充：brand suite 3项（2主流程+1冷进程参数恢复）通过，31.94s；覆盖13品牌浅/深色drawable、资源许可、手动选择/编辑/取消/自动/字母筛选、重命名保存和加密重开。仅本地资源/流程，不扩大到完整主题、TalkBack、真机或商店品牌审核。

API30 copy suite补充：隔离UI AVD实际1/1通过，51.92s，覆盖添加/编辑/OTP、URI/PNG剪贴板、删除撤销、Compose暂停渲染回调和冷启动恢复；debug APK c51c47ac…/androidTest27ca05fb…，系统健康/清理通过。不覆盖后端、系统认证、真机。

API30手动输入回归补充：manual suite 2项（主流程+冷进程参数恢复）通过，25.62s；覆盖高级表单、校验/重置/折叠、加密保存、Activity重建、冷启动和独立RFC OTP/URI/参数校验。仅本地UI，不覆盖后端/相机/系统认证/双设备。

API30错误备份回归补充：backup-invalid suite 1/1通过，67.91s；实际SAF拒绝篡改tag/截断/未知envelope/已认证未知版本，原密文/公共vault保持，正常控制恢复和不同PID冷启动通过。仅SwiftShader/API30，不覆盖写满/断电/其他Provider/真机。
