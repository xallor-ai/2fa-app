# Xallor 工程目标审计（2026-11-17更新）

本审计把目标拆成可验证交付物，保留范围边界。它不是“全目标已完成”声明；当前 Goal 继续 active。

最新自动同步候选3f34b5b：任务生命周期/单轮IO已拆分，共用会话与互斥边界保持；App双变体各104UT、Debug/test构建、工程263过/1权限skip及静态检查通过。独立API30 auto-sync/account-ui/architecture/lock-sync共12项已通过，范围限定Debug/API30/fixture；[专项](reviews/2026-11-17-auto-sync-governance.md)记录证据和边界。下表设备结果仍属于各自注明的历史候选。

be4334b测试夹具候选已完成独立API30四套验证：auto-sync/account-ui/architecture/lock-sync共12项，产品/test APK SHA分别绑定12cfad39…/49f5ac85…；四轮均真实后端或系统认证、0失败、进程/ADB/host收尾通过。旧auto-01启动前权限失败保留，不作为本候选失败或通过。

| 要求 | 当前状态 | 证据/限制 |
|---|---|---|
| Android 应用结构、加密保险库、OTP、URI/二维码、分组、应用锁、备份 | 已实现；API30限定回归通过 | `docs/current-state.md`、API30 local/about/groups/release-lock/release-backup 证据；真机、高 OS 未完成 |
| 账号注册、真实 SMTP、默认同步、云端密文 | API30真实通过 | `docs/release-account-recovery.md`、`docs/release-account-tls.md`；公网 SMTP 暂缓 |
| 独立客户端解密与生产 JVM 重启 | 已通过限定范围 | `independent-cloud-oracle.json`、恢复/管理专项；仅公开 fixture 参数与 API30 |
| Back/切账号/同步关闭/Home 锁晚回复隔离 | 四场景限定通过 | `docs/release-account-cancel.md`；Switch/Logout 的旧 socket 被取消，未宣称已解码回调覆盖 |
| 分组、云端编辑/删除/清空、旧 generation 拒绝 | management-12 已通过 | `docs/superpowers/plans/2026-11-16-r8-cloud-management.md`、`management-12` evidence；早期失败运行保留 |
| 同包证书负例与真实回复暂停 | API30同包限定通过 | `docs/release-account-tls.md`；仅默认 AOSP30、SwiftShader |
| 同次运行的恢复/TLS/取消扩展矩阵 | full-03通过，12业务native＋4环境控制、完整清理 | [`release-account-full.md`](release-account-full.md)；9e产品/f89d驱动/ff0服务，旧失败不改写 |
| 本地/锁/备份回归 | 9e5 release、lock、backup 通过 | `docs/current-state.md` 与 `evidence/r8-regressions-2026-11-16` |
| API30 网络策略回归（收尾治理后） | network-03 通过，System health/进程树/宿主后验/ADB 清理通过 | `evidence/r8-api30-cleanup-2026-11-16/network-03/`；仅平台明文策略，不是账号服务验收 |
| API30 local suite（收尾治理后） | local-01 18/18 通过，冷启动恢复通过 | `evidence/r8-api30-cleanup-2026-11-16/local-01/flow/summary.json`；debug APK c51c47ac…/androidTest 27ca05fb… |
| API30 损坏备份回归（收尾治理后） | backup-invalid-01 通过，错误输入拒绝且原库保持 | `evidence/r8-api30-cleanup-2026-11-16/backup-invalid-01/`；真实 SAF/冷启动/宿主收尾通过 |
| API30 release 应用锁回归（收尾治理后） | release-lock-01 通过，真实系统 PIN 生命周期和持久保护通过 | `evidence/r8-api30-cleanup-2026-11-16/release-lock-01/`；绑定9e5 release APK |
| API30 release 备份回归（收尾治理后） | release-backup-01 通过，SAF/独立解密/错误与恢复路径通过 | `evidence/r8-api30-cleanup-2026-11-16/release-backup-01/`；9e5 release，OpenSSL/scrypt oracle |
| API30 关于应用回归（收尾治理后） | about-01 通过，7 项 instrumentation/冷启动/MediaStore/路由通过 | `evidence/r8-api30-cleanup-2026-11-16/about-01/`；不覆盖真实邮件发送、商店评价或社区加入 |
| API30 manual 输入回归（收尾治理后） | manual-01 通过，主流程与冷进程参数恢复通过 | `evidence/r8-api30-cleanup-2026-11-16/manual-01/`；debug APK c51c47ac… |
| API30 brand 资源回归（收尾治理后） | brand-01 通过，13 个浅深色品牌资源与加密重开通过 | `evidence/r8-api30-cleanup-2026-11-16/brand-01/`；不覆盖商店品牌审核 |
| API30 groups 回归（收尾治理后） | groups-02 通过；groups-01 首个 URI 控件时序失败保留 | `evidence/r8-api30-cleanup-2026-11-16/groups-01/`、`groups-02/`；第二轮分组/搜索/详情/冷启动通过 |
| 工程脚本测试 | 11-17本机264项：263通过、1权限跳过 | `evidence/local/governance-2026-11-17/host-tests.log`；不等同产品UT或全设备矩阵 |
| 后端 fresh 测试 | `:server:test` 51 项，0 失败/错误/跳过 | `evidence/server-test-2026-11-16-post-ui/server-test-fixed.log`；真实分发/JVM运维测试包含在内 |
| CI | workflow/actionlint 静态检查通过；远端未执行 | `.github/workflows/verify.yml`、`evidence/final-workflows-2026-11-16-v2` |
| 可运行后端与源码交付 | 本地生产分发、源码包和证据包已 hash 固定 | `deliverables/2026-11-16-r8-account-cancel`、`deliverables/2026-11-16-r8-cloud-management` |
| 2026-11-16历史综合交付目录 | 绑定其manifest内源码提交、9e5 APK、f89d驱动、ff0后端和脱敏证据；不是后续治理HEAD | `deliverables/2026-11-16-r8-current-v3/MANIFEST.json`；wholeGoalComplete=false |
| 架构整改 | e02f181已有其构建/API30专项证据；16b8672已typed导航、3f34b5b已完整拆AutoSync生命周期/IO，896de5b已抽Import/Backup材料协调器，通用 AVD runner 已接入共享 OwnedEmulator | 测试资源仍分阶段迁移；cloud-after-03 及一个代表组合已限定通过但 after-01/02 失败边界保留，剩余 instrumentation/helper runner 生命周期、ReverseLease 全量和同步/恢复完整在途强杀仍未闭合，见治理计划 |

设备治理阶段结果：顺序双 AVD seed/recover/delete/verify/password 五阶段、同时在线 edit-delete、删除在途 before-lock/after-lock、sync-crash-02、恢复 backup before/after（含迁移后 after/legacy 重跑）、cloud recovery before、after-03、email-recovery-key/sync-disabled 的 before/after × legacy/damaged/missing 六种 selector 及 password/sync-enabled/after 三种 selector 均有独立 receipt；cloud after-01/02、旧 auto-01 和 profile-lock-03 的外部失败证据保留，不被后续成功覆盖。该清单不代表真机、高 OS、公网 TLS、release 或同步/恢复完整在途强杀矩阵已验收。
| 只读多端客户端基础 | b59e17e 增加 `CloudVaultReader` 与 E2EE 客户端契约，18项 account-client 测试通过 | `docs/client-sdk-contract.md`；不代表 Web/macOS/鸿蒙/小程序客户端已实现 |
| wire 数值边界治理 | SyncVersion epoch/revision 限制为 JS 安全整数，协议负例和 account-client 回归通过 | `protocol/src/main/kotlin/com/xallor/protocol/SyncProtocol.kt`；跨语言 schema/SDK 仍后续 |
| SDK/协议/文件锁补充治理 | aa0d826、822f1cf、68247fe；独立窗口强制重跑vault/account-client/protocol共67项，0失败/错误/跳过 | `evidence/local/governance-2026-11-17/independent-review/`；含真实HTTP取消与真实文件锁，不是Android设备验收 |
| Import/Backup材料与启动前取消治理 | 896de5b；App debug/release各92项UT通过，Debug/androidTest构建成功；独立API30 local18/architecture3/key-recovery3全部通过及全收尾 | `evidence/local/governance-2026-11-17/`；ec2d7a90产品/3c097a96测试包，仅Debug/API30/公开夹具；旧R8设备结果不继承 |
| 11-17材料所有权源码检查点 | 新文件名归档并记录文档提交、逐文件SHA及wholeGoalComplete=false | [`source-governance-2026-11-17.md`](source-governance-2026-11-17.md)；不是整个治理Goal完成 |
| 2026-11-16源码快照 | 固定为20e14954e76c343558d21c43e2a12595dc034b72；不可称后续治理HEAD | [`source-head-2026-11-16.md`](source-head-2026-11-16.md)；归档837文件、SHA见记录 |
| 高 Android 版本、真机、生物识别、物理相机 | 未验证 | 当前环境没有可用真机；API35历史尝试保留失败 |
| API36 当前健康门禁复核 | 未接受；三轮产品安装前均出现 SystemUI/Phone ANR | `docs/android-api36-entry-auth.md`、`evidence/r8-api36-2026-11-16`；无业务用例执行 |
| 公网部署、正式签名、商店发布 | 未执行 | 未获发布授权；使用 fixture origin 和临时测试签名 |
| 账号注销 | 后续功能 | 用户明确决定首版暂不加入 |

## 明确未闭合的失败

`cancel-final-01` 的新驱动完整扩展回归曾在邮箱恢复后的冷启动返回 `am start -W` timeout；系统无 ANR/crash，但根因尚未证明。后续增加了有限的前台 PID 观察，不延长产品网络超时，也没有把后续失败改写成通过。

较新f89d驱动在干净AVD的full-03已同次通过全部显式扩展矩阵，26次启动均Status:ok，未使用timeout观察分支；它是当前候选的独立接受结果，不改变上述7a0历史失败。full-01零业务前置拒绝和full-02后端临时目录失败亦保留原报告。

API36 2026-11-16 三轮新/对照 AVD 仍在产品安装前被系统健康门禁拒绝；系统 ANR 证据和保守的宿主收尾观察分别保留，未计作产品业务失败或通过。测试树收尾治理已加入真实子进程回归、宿主前后只读观察和四个通用 CI job 的 hash-pinned Python 依赖；它不能替代健康 Android 环境。

about 套件在旧 AVD 上因硬件键盘导致 IME 初始可见而失败；新建 `xallor_ui_api30`（关闭硬件键盘/lid）后 about 7/7、groups 1/1、network 1/1 和 local 18 项通过。两种环境结果分开保存。

最终源码包和工作树必须逐项校验；本文件本身只描述当前证据，不改变任何 APK、后端或运行数据。
