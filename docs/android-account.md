# Android 原生账号与本机会话

账号页面使用真实 `AccountController`、`core:account-client` 与账号密钥协议。设置入口展示昵称；未登录时显示登录/注册。密码与邮箱验证码登录共用页面，注册需要邮箱验证。邮箱认证只取得身份会话；缺少本机根钥时进入密码/恢复密钥解锁，不把邮箱登录成功当作保险库解密成功。

## 模块与数据边界

- `AccountScreens.kt`：Compose 表单、错误反馈、恢复密钥、昵称与改密码。密码仅在当前组合状态保留，提交时转交有清理责任的字符数组；不写 SavedState、日志或偏好文件。JVM 字符串副本不能保证擦除。
- `AccountController`：主线程管理操作与代次，后台线程运行网络/KDF/文件操作；一次只运行一个账号任务。绑定服务器 origin，拒绝带旧身份向另一个服务发送凭据。refresh 轮换成功后先持久化新会话，再发后续请求。
- `AccountLocalState` / `AccountLocalCodec`：版本、身份、origin、时限、令牌与密钥包校验；可拥有独立根钥和恢复钥。邮箱登录后的未解锁状态允许只有会话和密钥包。
- `noBackupFilesDir/account.bin`：通过现有 `EncryptedFileStore` 加密，使用本机设备密钥及独立 AAD `xallor:account-local:v1`。与本地令牌库共用设备解锁入口，文件和认证上下文分离。磁盘不保存原密码，不上传根钥/恢复钥。

关闭应用锁时沿用用户选择的无认证设备密钥包装；开启应用锁后离开应用会关闭账号控制器、取消请求、清除内存句柄，回来由系统认证重新取得设备密钥。取消不能撤销服务器已经提交的注册、改密或 refresh；再次进入以可读取的磁盘状态为准，必要时重新登录，不自动重放这些变更。

账号文件无法读取时保留原文件、清除可用账号状态并禁止后续写入，避免把损坏误当作新账号覆盖。账号文件故障不要求删除本地令牌库。退出登录先落盘清除本机账号材料，再尽力撤销服务器会话；离线退出不声称服务器已撤销。

## 服务配置

默认 `ACCOUNT_ORIGIN` 为空，本地令牌功能正常，主动登录时提示服务尚未配置。构建时通过 Gradle 参数设置实际 HTTPS origin，例如 `-PaccountOrigin=https://your-deployed-service.example/`（示例域名不是现成服务）。release 不读取 debug 地址偏好，不允许明文 HTTP。

专用 debug 测试可使用 `preferences/debug_account_origin` 指向 `http://127.0.0.1:<port>`，通过 adb reverse 连接实际宿主服务。这个偏好仅在 debug 构建读取；测试 SMTP 控制端点位于服务端 test classpath，不进入生产服务分发包。

## 运行验证

```powershell
. ./scripts/dev.ps1
./gradlew.bat :app:assembleDebug :app:assembleDebugAndroidTest :app:lintDebug :server:deviceHarnessClasspath
./gradlew.bat --stop
python scripts/android-account-http-tests.py --serial emulator-5554 --ui --reset-test-data --output evidence/local/android-account-ui
```

仅可使用专用模拟器，此命令明确清空 debug 测试应用数据。测试实际操作 UI 注册、密码登录、真实 SMTP 验证码登录、错误恢复密钥/正确密钥、昵称、改密码、退出和同步偏好；随后 force-stop 并启动另一个 instrumentation 进程，核对 PID 改变、账号显示和根钥解密能力仍在。

独立生命周期边界测试延迟一个网络响应以及损坏专用测试账号文件，检查取消、输入清理与禁止覆盖。这两项不是注册业务 E2E 的替代；成功状态以原始 instrumentation 日志为准。

## 当前外部与未覆盖范围

- [自动同步](android-auto-sync.md)已接入账号、Keystore 与真实后端，并在本轮API37实际验证上传、关闭同步和远端编辑刷新。[原生冲突选择](android-conflicts.md)、[云端副本管理](android-cloud-copies.md)和[双 Android 恢复](android-two-device.md)已实现；完整双设备/云恢复矩阵仍按验收矩阵分阶段记录，不能由单机结果替代。
- 本轮账号 UI 流程使用应用锁关闭状态；真实系统 PIN 的现有套件只证明它覆盖的本地流程，不能替代已登录账号的全部锁定/解锁组合测试。
- 解锁页已增加“无法解锁？”说明密码、恢复密钥、旧设备及独立备份的恢复边界；材料全失不能恢复现有令牌。最终设备流程未到达该弹框，渲染与完整流程仍待验。尚需验证真实邮件送达、公开 HTTPS 部署、真机生物识别，以及取消时服务器已提交后的全部重试/恢复组合。
- CI 已配置入口；本地运行不证明远端 CI 执行成功。
