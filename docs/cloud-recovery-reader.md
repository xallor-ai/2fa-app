# 失效库的独立云端恢复读取器

2026-11-03：`core:account-client/CloudRecoveryClient`已实现并通过模块UT与真实CIO/SQLite/SMTP集成测试。完整基线和账号的新库提交已在`VaultReplacement.prepareCloud`实现，见[提交接口](cloud-recovery-commit.md)。**Android锁定页已接入“从云端恢复”，当前9de4d9…Debug APK已通过API30真实后端/系统PIN的密码及邮箱恢复密钥两路径、冷进程继续同步2项设备测试。** 证据在`evidence/cloud-recovery-android-2026-11-03`；它与“从独立备份恢复后重新登录同步”是两条不同路径。

## 边界与接口

- 独立于旧设备密钥、旧账号文件与同步执行器。密码登录或邮箱验证会产生正常服务端会话；读取器不调用同步authorize/write/clear，不清空或修改云端副本。
- `recoverPassword`执行正式密码派生、身份验证、密钥包匹配、云端快照AEAD和结构验证，返回内存预览。账号/保险库身份与密钥版本必须一致。
- `requestEmailCode`与`loginEmail`仅验证邮箱身份。随后`recoverAfterEmail`仍要求密码或恢复密钥；错误恢复密钥可以在同一已验证身份下重试。验证码与邮箱绑定并检查有效期。
- 没有副本、已清空/停用、有效但零令牌、损坏密文均不产生可用于替换的空预览。读取前的head、快照head、解密后的head必须相同。
- `CloudRecoveryPreview`保留完整`SyncDocument`（包括分组删除历史）、独立拥有的账号根密钥及登录材料。`copySnapshot`和`copyAccount`返回调用方拥有的独立副本；结束必须关闭。不能把编码后的账号明文写入普通文件或日志。
- `requireCurrent`拒绝其他读取器/后来身份验证上下文的预览，并重验密钥包和远端head。它不是远端锁，检查之后云端仍可能变化，后续同步必须保留既有CAS/合并语义。
- 操作串行；`close`取消真实HTTP、清除内部邮箱状态并拒绝尚未交付的结果。已经交给调用方的预览由调用方关闭，不随网络客户端关闭失效。关闭读取器不承诺远程注销会话。
- 密码与恢复密钥CharArray无论成功、失败、已关闭或并发拒绝均清零；异常与toString不携带密钥/原始响应。

## Android宿主

锁定状态的云端入口共用无系统锁屏前置检查。`CloudRecoveryController`独立于旧设备库/账号，复用`AccountConnection`的正式HTTPS及Debug测试回环地址规则。UI区分身份验证、解密及卡片预览，确认前可设置账号同步。取消、Home、Activity重建关闭网络读取器与所有预览，清空表单和拥有的秘密数组，拒绝晚到回调；敏感字段不写SavedState或磁盘。

用户确认后重验预览，再通过`VaultReplacement.prepareCloud`新目录准备、真实Keystore创建/解包及原子切换。提交模块把登录材料用新设备密钥写入并实际重读验证，同时把完整同步文档/head作为新库同步基线，保留分组删除历史，不复用旧账号队列。提交前失败保留旧文件和选择。`VaultViewModel.replaceVault`由备份/云端恢复共用，工作线程在调度器返回前交付暂存库所有权；成功后重建Activity/ViewModel，无需再次密码登录即可继续同账号同步。VM负责关闭已交付的暂存事务，读取控制器关闭不代替提交取消门禁。

API30已验证密码/邮箱恢复密钥两路径、错误输入、取消新包装PIN、实际head响应暂缓期间Home取消、预览Home/Activity重建清理、成功后新进程同步、同步关闭偏好及旧文件保持。空/损坏/过期云副本有JVM验证，尚未全部补齐设备组合；恢复中Android进程终止、云端路径无锁屏专项、正式release、更多系统及真机仍需验证，不由JVM或其他路径的设备结果代替。

## 已执行证据

`evidence/cloud-recovery-reader-2026-11-03`记录：新增6项客户端UT，加既有7项，共13/13；JaCoCo模块行265/270=98.15%，原90%门禁通过。新增5项真实CIO/SQLite/SMTP集成测试通过，涵盖完整元数据/独立密钥所有权、邮箱身份和解密隔离、错误秘密重试、空/损坏副本、远端编辑/清空、跨读取器及认证上下文拒绝，以及真实head响应暂缓时的取消。服务端前后快照保持相同；没有将HTTP协议单元夹具称为真实账号服务验收。

本轮没有重新构建Android APK、全服务端测试、全核心测试、远端CI或真机。已有f120e5…APK及其设备通过范围保持历史状态。
