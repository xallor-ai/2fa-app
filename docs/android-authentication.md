# Android 应用锁与认证

应用锁使用 Android 系统 BiometricPrompt 和 AndroidKeyStore 的逐次认证加密操作。应用不保存或校验手机 PIN；系统负责选择可用的强生物识别或设备凭据。无安全性的滑动解锁不能满足认证要求。

## 会话与数据钥

随机数据钥只以包装密文保存在 noBackupFilesDir；包装上下文绑定版本、别名和应用锁状态。开启应用锁时，包装密钥要求每次操作认证。Cipher 初始化后交给系统 CryptoObject，系统认证成功才向操作写入 AAD 并执行 doFinal。取消或错误不能得到数据钥。

首次创建前若手机没有安全锁屏，提示设置锁屏或明确关闭应用锁，不静默降级。关闭应用锁前需解开旧包装；切换只重包装数据钥，不重写保险库内容，失败保留原文件。用户主动关闭应用锁后仍加密落盘，但不要求系统认证。

返回应用时自动启动系统认证；取消后保留锁定界面并可重试。离开时清理已解锁文档、会话和明文恢复预览，推进任务代次，拒绝旧结果。额外推进 UI 代次，避免后台期间 Flow 跳过短暂锁定状态而保留密码输入或详情 URI。显式离开正在认证的应用时取消当前系统操作；完成回调只消费一次。

本地文件写入与锁定通过提交门协调：已经进入原子替换的提交先完成，其余尚未提交操作在锁定后被拒绝。关闭会话不等待整个加密/文件流程；短暂工作副本由操作 finally 清理。Windows 的访问拒绝只有限重试同一次原子替换，不重跑业务变更，不删除原目标。

## 导出与系统文件窗口

Android 16 的进入认证需等待 Activity 同时 RESUMED 且获得 top-resumed；自有 Dialog 可以持有窗口焦点。请求只消费一次，离开时重新登记，不放宽系统逐次认证。修复原因、当前 R8 产物和设备证据见[前台认证验证](android-api36-entry-auth.md)。

应用锁开启时，每次导出使用新的包装钥解密操作再次认证；先前解锁不是本次导出的授权。取消后不创建待保存备份。应用锁关闭时，导出使用独立备份密码，不另加系统认证，这与用户选择的应用锁状态一致。

进入文件选择器后，明文会话锁定，但已加密的待保存内容可以完成单次写入。返回应用仍需系统认证。界面中的密码不跨锁定保留；恢复已解密预览会被清理。进程终止导致待导出任务丢失时，不报告保存成功。

## 可复现验证

相机权限请求由 Activity 统一登记。Android 的权限弹窗会触发 pause，甚至 `userLeaving=true`，因此请求进行中的这两个通知不单独结束会话；若应用真正进入 stopped 状态，仍锁定并清理未完成迁入。权限回调结束后恢复通常的立即锁定行为。系统认证用例新增拒绝/允许权限后批次仍在、取景后 Home 清理批次、重新认证后拒绝旧扫描回调的断言；通过范围以报告为准。

```powershell
. ./scripts/dev.ps1
./gradlew.bat :app:assembleDebug :app:assembleDebugAndroidTest :app:lintDebug
./gradlew.bat --stop
python scripts/android_emulator_tests.py --avd xallor_api30_aosp --suite auth --gpu swiftshader --memory 1536 --cores 2 --reset-test-data --output evidence/local/auth-new-attempt
# 已经由调用方管理专用模拟器时，也可直接运行子脚本：
# python scripts/android-auth-tests.py --serial emulator-5554 --reset-test-data --output evidence/local/auth-child
```

仅对专用模拟器运行。脚本验证 emulator、已启动及非 root 属性，没有原凭据才设置公开测试 PIN；不替换已有凭据。只清理 debug 包。`TestCredentialLease` 只拥有本次新设置的 PIN，finally 即使 force-stop 失败也独立尝试移除该 PIN；锁屏控制必须读回与原状态一致。失败不写成功回执，不因测试失败而跳过清理。若宿主强制终止导致 finally 无法执行，须人工核查专用模拟器，不能将残留凭据误认为真实用户凭据。

报告位于命令指定的新空目录，通用入口的子脚本记录在 `flow/`：测试结果、APK 哈希、8个行为检查点、实际系统认证次数及 PIN/锁屏控制清理结果。明确名称的公开测试文件通过 debug 内部目录、非 root run-as/base64 及两端 SHA256 传输，不依赖外部目录访问或移除 FLAG_SECURE。用例覆盖实际系统 PIN、返回自动认证、取消不泄露令牌、认证中离开、相机权限与未完成迁入、导出再认证及取消、AOSP/Google 系统文件窗口返回、关闭锁后的行为。部分迁入数据为取景页内注入的公开夹具，不等于官方导出物理扫码。另有独立 Keystore 测试验证缺失密钥/损坏包装不被重建覆盖。

2026-11-03，当前默认应用 `479933…` / 最终测试 `03bb59…` 在 API30 AOSP host 图形完成1/1：7次实际系统PIN、8个检查点，instrumentation93.982s/flow119.22s/AVD173.44s。自身PIN移除、原锁屏控制恢复、UID2000/当前系统健康/自有AVD及隔离ADB退出均通过。未移除FLAG_SECURE或伪造认证，无截图视觉验收。第一次SwiftShader启动SystemUI ANR发生在应用安装/PIN建立之前；第二次host模式在保存后等待可能匹配输入草稿的密文比较上失败。最终仅把首页等待改为搜索框与非输入框令牌同时出现，保留全部原比较；失败记录和诊断保留，不宣称确认唯一根因或修复产品代码。详见 `evidence/system-auth-api30-2026-11-03`。

历史 API35 证据仍仅对应当时版本。以上不能证明物理指纹/面部识别、厂商系统、全部 API 版本、来电中断、账号同步与锁定组合、双设备恢复或正式安全审计完成。底层密钥失效目前保留原文件并提示错误，完整的应用内恢复引导仍待实现。最新实测状态以验收矩阵和报告为准。

## Android 官方参考

- [BiometricPrompt](https://developer.android.com/reference/android/hardware/biometrics/BiometricPrompt)
- [CryptoObject](https://developer.android.com/reference/android/hardware/biometrics/BiometricPrompt.CryptoObject)
- [KeyGenParameterSpec.Builder](https://developer.android.com/reference/android/security/keystore/KeyGenParameterSpec.Builder)
