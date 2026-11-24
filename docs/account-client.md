# Android / JVM 账号网络边界

`core:account-client` 提供共享生产网络实现，Android 使用相同代码，不依赖 Ktor 服务端或 JDK 专用 HTTP 客户端。UI、密码派生、持久会话、同步与任务代次属于调用方；网络层完成并不表示这些功能已接通。

## 接入约束

- `AccountEndpoint.https()` 只接受 HTTPS origin，不接受用户名、密码、查询、fragment 或子路径。不硬编码尚未部署的公共 API，不在未登录时探测服务器。
- `loopbackForTests()` 只接受显式 `http://127.0.0.1` / `http://[::1]`，不允许公共 HTTP、localhost 别名或 10.0.2.2。Android 专用模拟器通过 adb reverse 连接回环服务；debug network-security 只放行 127.0.0.1，release 保持禁止明文。Android 新增 INTERNET 权限；核心离线操作不因此发起请求。
- 固定 OkHttp 5.5.1；TLS 使用平台信任与主机名验证，没有宽松 TrustManager。无 Cookie、磁盘缓存、请求/响应日志或自动鉴权器；拒绝重定向，禁连接故障自动重试。带正文的变更请求标记 one-shot，服务端 503/Retry-After 也不能重放刷新/注册/改密。
- 连接最多 10 秒，读/写各 15 秒，总调用 30 秒；请求与响应均最多 16 KiB。严格 UTF-8/JSON/Content-Type，未知字段、无效令牌/时间/修订、互斥邮箱结果、账号 scope 不符均拒绝。错误只暴露固定类别、HTTP 状态和白名单错误码，不附原始响应、URL 或底层异常。
- 上述 16 KiB 为账号请求默认限额。同步快照 GET 响应与 PUT 正文单独扩大为 12 MiB，其他同步接口仍用默认限额；检查快照 Base64/信封大小和 scope，写入/清除回执须绑定 operationId、epoch、revision、generation。具体协议见 [同步说明](sync-protocol.md)。
- 密码登录要求调用方传入派生参数的 scope；已登录账号资料、昵称、refresh 和密钥包读取都要求已知 scope，响应不能悄悄切换账号。改密码返回的修订必须恰好加一。邮箱验证码登录尚无已知 scope，调用方还需核对所验证邮箱及后续解密身份。

## 取消与密钥所有权

每次方法调用只创建 `AccountCall<T>`；`execute()` 才发请求，只能执行一次。必须在工作线程调用。`close()` 取消网络并拒绝晚到返回；关闭 client 会取消所有已创建调用并拒绝继续创建。

Android 协程桥接需要在取消时立即关闭 call，而不是等阻塞 `execute()` 返回；结果交付前还必须核对账号/应用锁任务代次。网络取消不能撤回服务器已提交的事务，也不能撤回已经返回给调用方的 DTO。取消注册、改密码或刷新后需要重新认证/读取当前状态，禁止盲目重复非幂等操作。

client 不保存根钥/恢复码、原密码或长期会话。JSON DTO 仍可能产生不可保证清理的 JVM String 副本；不能声称内存完全擦除。准备请求的字节在完成/取消时清理；KDF 与根钥句柄由 `core:account` 和 Android `AccountController` 管理。

## 实际验证入口

```powershell
. ./scripts/dev.ps1
./gradlew.bat -PcoreOnly check jacocoTestReport
./gradlew.bat :app:assembleDebug :app:assembleDebugAndroidTest :app:lintDebug :server:deviceHarnessClasspath
./gradlew.bat --stop
python scripts/android-account-http-tests.py --serial emulator-5554
```

网络边界 UT 使用可控 HTTP responder 测试恶意/畸形响应、请求方法/Authorization、无 Cookie、拒绝跳转/重试、大小与取消；这些回应夹具不是业务 E2E。独立 `AccountClientIntegrationTest` 使用真实 CIO、SQLite、SMTP，跑共享生产客户端的注册/密码/邮箱/恢复/改密/refresh/退出。

设备脚本启动测试 classpath 下的真实本机服务，真实 SMTP 准备临时账号，把随机测试材料送到专用模拟器；Android 用生产客户端与 ART 加解密执行密码登录、密码/恢复码解包、改密撤销、昵称、刷新/退出。脚本移除 adb reverse、删除临时输入并停止自己启动的 JVM，不清空已有 debug 保险库；仅接受模拟器。测试材料只用于这个临时服务，不允许替换成用户账号或真实密钥。

设备结果不是 Compose 登录页面、加密持久会话、锁定时网络取消 UI、同步或双设备 E2E。执行状态与 APK 哈希以 `evidence/`、`docs/progress.md` 为准。

原生 UI、安全会话/根钥持久化、任务代次、串行刷新、注册恢复码保存及邮箱登录后解密分流现已接入，见 [原生账号与加密会话](android-account.md)。新增 `--ui --reset-test-data` 设备入口覆盖实际 UI 和换进程恢复；普通网络测试的历史证据范围不变。同步状态机已接入；已验证的锁定与取消组合见[同步与应用锁](android-lock-sync.md)。

`AccountSyncRemote` 现将正式网络方法接到 `SyncRunner`，逐次通过宿主提供的 access 回调获得凭据，并允许宿主执行器管理当前可取消 call。它不持有根钥或刷新会话；完整责任、错误分类和 `--runner` 设备入口见 [同步执行器](sync-runner.md)。
