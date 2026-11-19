# 双 Android 恢复与离线收敛

本文描述交替冷启动的换机流程；2026-11-11新增的[两端同时在线专项](android-concurrent.md)已另行验证同条目编辑及离线修改对删除冲突。两种范围分开记录，不能互相替代。

`TwoDeviceRecoveryTest` 与 `scripts/android-two-device-tests.py` 使用两个独立 AVD、各自应用数据盘和 Android Keystore，并连接同一个持续存活的真实 CIO/SQLite/SMTP 测试后端。全部业务操作经 Compose 界面和正式控制器完成，不用第二个 HTTP 测试客户端代替第二台 Android。

为了限制宿主内存占用，两个 AVD 交替冷启动。该方式覆盖换机、离线后重新进入和正常冷启动恢复；不证明两台同时在线的竞争，也不证明在网络/磁盘提交中途强杀后的行为。

## 阶段

1. A 手动添加两条公开测试凭据，密码登录，自动上传。
2. B 全新本地库，邮箱验证码登录。确认只有会话、没有解密根钥或令牌；错误密码不能解密。“无法解锁？”按需说明恢复材料全失的边界，关闭说明也不会绕过解密。通过独立恢复密钥解包并下载两条原令牌，修改其中一条的账号别名并自动上传。
3. A 重新冷启动，使用自己的持久会话、Keystore 和保险库接收 B 的修改。通过详情页删除一条，等待真实撤销期限及自动上传。
4. B 重新冷启动，自动接收删除；原令牌 ID 不复活，另一条保留。
5. 清空 B 的专用 debug 测试数据，密码登录重新下载剩余令牌。检查新的设备密钥封装不同于 B 上一次实例。

每阶段比较原令牌 ID、名称、公开密钥和算法/位数/周期。阶段之间只传递公开测试账号材料、非敏感预期 ID 和封装摘要；不复制应用保险库、账号密文、Keystore、数据盘或私钥。A/B 的 Android ID 和本地密钥封装摘要必须不同；各自冷启动前后 Android ID 和封装摘要应保持，boot ID 必须改变。邮箱码来自真实本地 SMTP 接收器，不能当作公网邮箱送达证据。

## 运行

使用两个专用、已创建但没有运行的 `xallor_` AVD，拒绝同名 AVD、物理设备和占用的 5554/5556 端口。脚本自动安装 APK，并且仅在明确标记的阶段清空 `com.xallor.app.debug`；需显式 `--reset-test-data`。AVD 自身不会被删除。

```powershell
. ./scripts/dev.ps1
./gradlew.bat --max-workers=2 --no-parallel :app:assembleDebug :app:assembleDebugAndroidTest :app:lintDebug :server:deviceHarnessClasspath
./gradlew.bat --stop
python scripts/android-two-device-tests.py --avd-a xallor_api35 --avd-b xallor_recovery_api35 --reset-test-data
```

每阶段保留 instrumentation 原始日志、系统 crash/ANR 事件和截图；任何 crash/ANR 都拒绝验收，即使业务断言通过。失败时额外保存 crash buffer、应用退出原因和设备内存信息。各阶段还核对 APK 哈希，避免运行中换包。

脚本为本轮启动独立的回环 ADB server，结束时只停止自己创建的进程，不重启用户默认 ADB。公开测试输入和截图/报告通过 debug 应用的 `run-as` 私有目录传输，逐文件比较设备端和主机 SHA-256；不依赖 Android 版本不同的共享存储权限。截图同时检查可见帧及系统 ANR 对话框。

安装前检查本次启动的系统事件和非 root adb；系统已 ANR 时立即拒绝继续业务验收。失败收集 system log、DropBox 应用/系统 ANR 和退出原因；系统可能未产生完整堆栈，不能把空文件解读为没有问题。`--disable-vulkan` 可独立诊断 GLES 图形路径，但不豁免健康检查。2026-11-02 的 GLES 尝试仍在应用安装前被 System UI 启动 ANR 拦截。

整体汇总只有全部阶段成功、服务停止后才写出；错误不会生成通过汇总。输出目录必须为空，避免混入上次结果。脚本移除自己创建的 adb reverse、临时输入并停止自己启动的模拟器和服务。

`receipt.json` 分别记录每阶段业务结果、收集完截图后的系统健康及清理结果；`backend-receipt.json`、`run-receipt.json` 在失败时也记录服务和自有 ADB 的退出状态。任何阶段未全部满足门禁，不进入下一阶段。单次启动探测超时只记录观察失败，在总启动时限内继续观察同一进程，不因此重启模拟器或清除系统事件。

CI 的双设备 job 分别配置 API 30 AOSP 与 API 35 Google APIs，两个矩阵项均需通过，无 `continue-on-error`。本地 API 30 可使用 `--avd-a xallor_api30_aosp --avd-b xallor_recovery_api30_aosp`；版本间结果分别记录，不能用 API 30 代替 API 35。配置存在不等于远端 CI 已执行。

输入用例点击可见字段，确认焦点，并等待实际系统 IME/视口稳定后才输入；按钮必须可见、可用且仅单击，导航另检查目标页面出现。JSON 记录各字段的窗口状态，不记录输入文本。该普通输入场景不等价于覆盖所有键盘动画中的操作。截图只对专用 debug 包的公开夹具临时解除主窗口安全标志；说明弹框在该范围内创建、拍摄、关闭后恢复标志，正式应用的 `FLAG_SECURE` 策略不变。

每次只运行一台，默认 2 GiB RAM/4 个虚拟 CPU、SwiftShader。使用 540×1200 framebuffer 和 210 dpi，保持 Pixel 6 原 1080×2400/420 dpi 的逻辑尺寸，降低渲染开销；该显示密度设置保留在专用 AVD。可明确传入 `--gpu host --memory 1536` 适配内存有限的宿主，汇总记录实际配置，不能据此宣称默认配置也已通过。不将系统无响应算作正常 UI。`runtime-*` 是本地临时测试服务数据库，归档仅包含摘要、报告、日志与公开截图。

## 验收边界

执行结果应以 `evidence/` 的真实报告为准，添加脚本或编译不等于通过。应用锁关闭；系统锁同步组合、双端同时在线冲突、备份文件双设备恢复、在途强杀、真机和公开 TLS/邮件仍需独立验证。没有证明所有恢复材料丢失时可找回数据；正式产品应明确说明该限制。


## 已执行结果

2026-11-03 API 30 AOSP 的两个独立 AVD 连续五阶段 5/5 通过，总 452.02 秒；实际密码和恢复密钥换机、邮箱认证不可解密、编辑与删除冷启动收敛均有真实 UI/后端证据。非 root、系统健康、不同身份/封装及清理门禁通过。六张截图已查看、11 个设备文件摘要匹配。精确 APK、三次失败与最终运行见 `../evidence/two-android-api30-2026-11-03/README.md`（外部历史证据目录）。一次历史 ADB 输入传输失败未复现，根因未确定；新诊断不会自动重试。API 35、应用锁组合、并发及其他上述边界仍未验收。
