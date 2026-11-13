# 测试IME设置恢复与冷启动对照

2026-11-14。仅修改测试工程脚本，不改产品交互或App二进制。产品仍为R8 `e07b6d9271b74732b3169cb2af5b1d7cb954d7ac6b7f51af9769b0a250d24e14`，独立UID驱动 `5e98bd6e53b53577447c67f56a4fe42b85eae1bde8274e48cf63bea1fa944005`。

## 观察与实现

上一阶段恢复 `show_ime_with_hard_keyboard=0` 后即时读回0，下一次启动却读到1。新隔离对照再次观察到该差异：无App安装，原1→0稳定采样及sync→启用1稳定及sync→旧helper恢复读回0→2.36秒后模拟器退出；下一冷启动为1。另一次原helper在真实release锁流程后却冷读0，因此不能称旧实现必定失败，或断言唯一原因。

Android settings 的即时读取不构成本项目的持久化证明。AOSP的[SettingsState比较源码](https://android.googlesource.com/platform/frameworks/base/+/563c700/packages/SettingsProvider/src/com/android/providers/settings/SettingsState.java)包含异步写入机制，但比较commit不等于BE2A镜像精确源码；android-16.0.0_r1原文件抓取超时。异步写入/guest文件系统缓存只是待验证解释。

`ImeVisibilityLease.restore()` 现增加固定3秒窗口内的**离散采样**：观察到原值变化立即拒绝，不重写覆盖、不重置截止；随后执行guest `sync`，再读回一次，才清除armed/写restored。记录配置窗口、实际样本数、实际elapsed、sync完成与限定scope。sync不会保证所有尚未发起的用户态写入已完成，轮询也不保证采样间从未变化；不能将其称为通用Android耐久API。

四项新增工程用例先在旧实现全部失败：模拟的下一启动值仍为1、晚改写未拒绝、sync故障未拒绝、sync期间改写未拒绝。实现后与原五项共9项通过21.102秒；最终全工程173项中172通过/1项因宿主禁止symlink跳过，28.821秒。模拟设备只是协议测试，真实证明另列。

## 真实设备结果

全部在原完整AOSP API36 revision2/ext17、SwiftShader、4核、请求2048MiB/实际约2.5GiB、非root adbd UID2000执行。每个独立冷probe使用新自有ADB服务，记录不同kernel boot ID；无App私有文件读取、无清事件或禁系统包。

- 对照原helper：真实受保护release锁1项，native46.680/外层97.58秒，原0恢复后独立冷读0，随后外层原1恢复并再次冷读1。
- 增强helper首轮：native16.332/外层70.55秒拒绝，初始XML是SystemUI锁屏，0次PIN、未进入App业务。新helper完成13次采样/3.031秒+sync；紧急清理下一冷probe读0并恢复外层1。该轮不能计业务成功。
- 补齐屏幕前置后：真实受保护release锁1项通过，native41.043/外层92.67秒。原0恢复记录13次采样/3.109秒、sync成功；随后冷probe读0，再恢复外层原1，另一个冷probe读1。最终三probe、业务轮系统健康/PIN/锁屏状态/本轮自有AVD与ADB退出均通过。

屏幕前置只作用于release/release-lock/release-backup：在创建任何测试PIN前，`locksettings verify` 无旧凭据参数必须确认原无凭据，再WAKEUP和dismiss-keyguard。原有凭据会拒绝；不清凭据、不关闭安全锁。`unsecuredScreenPreparedBeforeCredential` 只表示检查和命令成功，实际初始UI与后续PIN由原生断言证明。原真实IME窗口5秒断言、错误/取消认证及业务期限保持。

三个早期throwaway诊断因未安装包命令退出码、help命令非零、复用ADB中的离线残留而停止，均保留，不算业务通过。前两轮没有进入核心对照；第三轮保留了即时恢复0，后续使用新ADB继续观察。最后一轮成功不抹去首轮系统锁屏失败。

## 范围与证据

本轮证明当前镜像/引擎/退出方式下的上述受控对照；旧不稳定差异的唯一根因、其他系统/断电场景仍未确认。新runner的原生实测仅此release-lock，其他suite不继承为新runner已重跑；产品不变，其旧六项结果仍属于原阶段各自命令和驱动。没有重新构建App或后端，也不宣称完整R8网络/云恢复、高版本矩阵或整体Goal完成。

原始输入、失败、报告、独立只读审查在 `evidence/ime-persistence-2026-11-14/`，最终链条为 `enhanced-awake/`。不存在公开上线/真实公网SMTP或商店发布。下一段正式包账号网络按[设计](superpowers/specs/2026-11-14-r8-account-network-design.md)和[实施计划](superpowers/plans/2026-11-14-r8-account-network.md)执行。
