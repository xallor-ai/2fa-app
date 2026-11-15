# R8账号与网络真实验收设计

状态：2026-11-14原始工程设计；2026-11-15已实现默认TLS环境、生产fixture/SMTP桥及正式CLI，并通过一个AppLock OFF账号业务切片。完整设计矩阵仍开放，最新实施/限制见[runbook](../../release-account-cli.md)与计划。产品需求以 `outputs/当前产品与UI规范.md` v0.38 为准。用户已授权常规技术选型与完整开发/UT/E2E，UI不改，公网账号/SMTP暂缓，暂无真机。

## 当前代码与缺口

- `app/build.gradle.kts` 已支持 `-PaccountOrigin`；e07包此值为空，不能直接用于账号网络验收。
- `app/src/main/java/com/xallor/app/account/AccountConnection.kt` 的release只读BuildConfig并要求HTTPS；SharedPreferences调试端点只在DEBUG生效。
- `core/account-client/AccountClient.kt` 用系统默认OkHttp信任、禁重定向、严格scope/回复校验及取消接收门。不能替换证书检查或把HTTP测试端点引入release。
- `server/src/main/kotlin/com/xallor/server/ServerMain.kt` 的生产入口负责真实CIO/SQLite/会话/限流/SMTP。既有AndroidAccountHarness是test classpath入口，debug用例还会向产品私有目录写测试输入，不能当独立UID的R8验收。
- 现有 `device-tests` 是独立UID UI驱动；`ReleaseUiDriver`、普通系统PIN、独立备份与剪贴板接收可复用。现有driver没有INTERNET权限，TLS预检仅增加测试驱动权限。

## 选择

使用新建专用完整AOSP API30测试AVD准备临时系统CA，产品仍走默认信任。先独立验证系统CA正例和不受信任链/主机名不匹配负例，再构建指向 `https://127.0.0.1:18443` 的新R8，实际UI访问本地TLS入口→生产ServerMain JVM→真实loopback SMTP协议端点。普通用户CA/debug-overrides不满足当前release边界，见[Android官方说明](https://developer.android.com/privacy-and-security/security-config)。公网CA/SMTP依用户要求暂缓；不将测试CA嵌入产品。

环境引导可在新AVD系统镜像中使用root安装CA；引导期间产品未安装。业务测试前必须adb unroot并读回UID2000，产品非debuggable且无测试provider。记录bootstrapRootUsed，不称全生命周期无root。使用-writable-system的测试副本/overlay，前后核原SDK系统镜像摘要；不改原API30/API35/API36 AVD，不关闭TLS验证、系统健康或业务门禁。失败不推进真实账号验收。

2026-11-15实验修订：常规-writable-system/remount未得到可写系统且重启路径失败，均拒绝保留。实际通过方案使用普通只读系统：复制全部原138个公开CA到新建自有目录，加入1个CA、设置对应SELinux类型后临时bind为系统CA视图；不修改原SDK字节或产品信任策略。该方案已通过默认信任四控制及首产品流程；root仍限产品未装时、业务UID2000。后续正式CLI按此已验证机制实现，不能将原方案文字当已通过。

## 组件与接口

1. `scripts/android_release_tls.py`：只生成临时CA及三种leaf（有效SAN127.0.0.1、错误SAN、非信任CA），管理自有TLS代理/SMTP/生产JVM和reverse映射。代理转发真实请求与回复，响应暂停用于故障/取消验证，禁止记录认证头、密码、验证码、恢复密钥或正文。
2. `scripts/android-release-account-tests.py`：启动隔离服务、审计精确APK，协调独立UID驱动，收集脱敏proof、真实后端持久化和资源清理。只用run-as驱动自己的临时输入目录，禁止run-as/读取产品私有文件。
3. `device-tests/.../TlsEnvironmentTest.kt`：用正常Android应用默认信任验证环境；不等同产品网络业务通过。
4. `ReleaseAccountDriver.kt` 与账号/同步/取消测试：实际点击现有“登录/注册”“创建账号”“获取验证码”“密码登录”“验证码登录”，从真实SMTP收到当次邮件后通过驱动私有一次性桥输入UI。恢复密钥只通过用户可见复制流程获得，运行期暂存，最终删除，不落JUnit或交付证据。

控制桥消息携带随机caseId、请求序号、邮箱及用途；过期/重复/错case拒绝。邮箱使用生成的`.test`夹具，生产服务秘密随机32字节保存在自有运行目录，运行目录与临时私钥不进源码/证据包。记录值的摘要或计数，非全量秘密扫描认证。

## 验收矩阵

| 组 | 必须观察的真实结果 |
|---|---|
| 环境 | 默认信任拒绝未知CA；安装系统CA后有效链及SAN成功；可信链但错误SAN、未知issuer均拒绝；业务前UID2000 |
| 注册/密码 | App UI邮件注册→取得恢复密钥→自动同步真实令牌/组→退出→密码登录；生产JVM重启保留账号/云包；App不同PID恢复及独立OTP |
| 邮箱/解密 | 真实邮件验证码登录只验证身份，错误码拒绝；必须密码或已保存恢复密钥才解云数据；正确解锁/取消/重启不混淆 |
| 同步/身份 | 默认开与显式关闭、保留云副本、云编辑/删除/清云epoch门禁；独立登录读取的云内容与UI写入相符 |
| 取消/晚响应 | 代理暂停真实服务器响应，Home/退出/切账号后释放，旧回调不得恢复敏感UI或写入新身份；重新认证可继续 |
| TLS负例 | 相同产品包拒绝未知issuer/错误SAN；没有关闭hostname verifier、信任全部或cleartext放行 |
| 生命周期 | 每轮前后系统健康、已知PIN与锁屏状态、IME恢复范围、映射/进程/临时材料清理，任一失败拒绝整轮 |

覆盖多组用例分别计数、逐APK/driver/源输入绑定。API30的成功不继承到API36/真机，不宣称公网投递、正式签名、远端CI或整体目标完成。后续仍需当前产品其余R8本地/恢复以及平台矩阵，不能把环境probe替代账号业务。
