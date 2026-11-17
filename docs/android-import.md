# 扫码与 Google 迁入

本模块接通原生 CameraX 取景、ZXing 本地识别、标准 URI 和 Google 多码导入。正式导入不上传图片或密钥，不依赖网站接口；当前实现只生成 TOTP，不将 HOTP 等不支持项转换为其他类型。

## 数据与提交边界

- 首页加号进入标准扫码；设置的 Google 迁入入口进入多码收集。相机权限只在用户点击允许时请求，标准扫码保留手动输入入口。
- `QrFrames` 读取 Y 平面并按 rowStride/pixelStride 复制有界灰度数据，ZXing 只识别 QR；每帧在 finally 关闭，临时灰度数组清零。生命周期退出解除绑定，旧 analyzer 回调不能更新新页面。
- `ImportCoordinator`拥有扫描代次、`PendingImport`及无种子的显示预览，不持有主保险库或设备密钥；`PendingImport`只持有内存暂存对象。多码可以乱序，重复页不会重复计数，混批/缺页不能完成。全部收齐才预览；密钥和算法参数共同判重，服务名称不是凭据身份。
- 预览显示可导入、重复和不支持数量，以及不支持的原因分类。重复项不可选择；允许只导入部分支持项。
- 确认前不改写保险库。`PreparedImport`拥有独立编码副本，扫描会话取消不关闭正在提交的副本；在真实加密文件事务中再次去重、合并，结束后清零。任务启动前取消也由`launchOwned`清理；成功后清理扫描暂存。取消、应用锁锁定或Activity重建会放弃未提交的收集结果；过期代次回调被拒绝。进程退出不保留迁入明文。
- 系统相机权限弹窗引起的短暂 pause 与真正离开应用分开处理。开启应用锁时，Home/应用停止仍锁定并清理收集；此分支必须由真实系统权限和 PIN 设备测试验证，不能只看代码。

## 测试层次

1. 核心 UT：标准 URI、Protobuf 限额、批次与冲突、不支持项、取消后的所有权和跨批/现库去重。
2. `QrFramesTest`：真实生成的公开测试二维码经旋转灰度图解码，以及空白和超限输入。
3. `ImportFlowTest`：安装 APK，公开测试 QR 经真实 ZXing 解码后进入与相机相同的回调；操作实际预览、取消、选择和加密文件提交。另通过系统权限窗口拒绝/允许相机，并等待实际模拟器分析帧，再退出重开取景。
4. 系统认证套件检查开启应用锁时的权限窗口和迁入生命周期。最终通过与否以对应 instrumentation 报告为准。

第 3 项将二维码栅格解码与真实相机帧接入分别验证，并不意味着模拟器摄像头拍到了该二维码。尚须使用 Google Authenticator 官方应用生成的公开测试账号导出码，完成物理相机扫描、光照/旋转/多页、不同系统版本与厂商权限窗口兼容验证。当前不得声称这些验收已通过。

## 实测记录

2026-11-02 实测：核心报告 121 条通过，本地 11 条设备套件与冷启动恢复通过，系统 PIN 套件 1 条通过。证据分别见 `evidence/core-import-2026-11-02.json`、`android-import-2026-11-02.json`、`android-import-auth-2026-11-02.json`。截图方式修正后的专项重跑单列 `android-import-capture-2026-11-02.json`，正式 APK 相同，测试 APK 哈希不同；没有把专项重跑当成整套重新执行。

## 依赖

CameraX `camera-camera2`、`camera-lifecycle`、`camera-view` 固定为 1.5.3；ZXing 沿用工程固定版本。使用生命周期绑定并在分析完成后关闭 ImageProxy，参考 [CameraX 图像分析文档](https://developer.android.com/media/camera/camerax/analyze)。版本选择参考 [AndroidX Camera 发布记录](https://developer.android.com/jetpack/androidx/releases/camera)，不声明该固定版本是最新版本。
