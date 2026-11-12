# 资料查询在途锁定与网络资源关闭

2026-11-12。范围为 T05 的资料写回与应用锁，以及客户端生命周期资源关闭；不代表完整目标完成。原始结果、失败对照和候选清单位于 `evidence/profile-lock-late-2026-11-12/`。

## 实现与发现

资料扩展仍为可移除 hook。预先让另一同 UID、不同 PID 进程持有真实索引文件锁，实际 GitHub HTTPS 响应返回后，观察生产 `ProfileStorage.apply → SyncJournalStore.updateLocalIf → EncryptedFileStore.withFileLock` 等待栈，再真实 Home 锁定。旧写句柄关闭、任务取消、旧库不可读；释放锁并等待旧任务完成，索引密文不变。PIN 返回后第一条原始 URI 保持且没有资料绑定；新扫码正常取得公开账号 ID，实际 CIO/SQLite 同步密文经独立对端解密核对；force-stop 后新 PID 再次读取确认。

首次执行发现真实产品问题：ViewModel 在主线程关闭扩展时，OkHttp 连接池的 TLS close_notify 触发 `NetworkOnMainThreadException`。虽然业务 JSON 报告通过，JUnit 未正常完成且系统健康失败，驱动拒绝计为成功。进一步用真实公网 TLS 填充 AccountClient 连接池，在主线程关闭，同样复现异常。

两个客户端现在同步关闭接收门，随后由各自后台线程取消网络、关闭执行器并回收连接池。AccountClient 既有 pending AccountCall 取消仍同步执行；不宣称所有取消都无主线程工作。关闭返回不等于全部后台资源已释放，设备测试另等待执行器 shutdown 和连接池归零。没有修改 TLS 校验、端点、超时、重定向或重试策略。

移除扩展的实际编译另发现 App 意外依赖扩展传递引入新版协程。App 现直接声明其自身需要的 coroutines-android 1.11.0；该版本已在默认启用构建图中使用。移除扩展不再影响 App 的取消 API 编译。

## 已执行设备证据

默认修复候选产品 `c964d01ed3536ae3998336da810fbae66545a1478c5a99f894074b2e110712fc`、测试 `8b2c3fa96595f1557fe9a032316756d2fbf75e6502b08fe1152fc42b1d77d120`：

| 目录 | 实际范围 | 总耗时 |
|---|---|---|
| fixed-http-close | 真实匿名 GitHub /zen TLS 连接、主线程关闭账号客户端、资源释放，1项 | 75.34秒 |
| fixed-profile-lock | 真实公开 /users/octocat、应用锁/新扫码/真实加密同步与新PID读取，2阶段 | 117.83秒 |
| fixed-account-ui | 账号2业务阶段及2生命周期边界、冷进程恢复 | 135.00秒 |
| fixed-auth | 真实系统PIN、相机权限/导入与导出路径，1项 | 145.39秒 |
| fixed-local | 17业务、1隐私诊断及冷进程恢复 | 239.03秒 |

这些 API30 AOSP 非 root 运行均通过 JUnit、系统健康及自有 AVD/ADB 清理。资料专项另确认测试 PIN、文件锁辅助进程、后端、reverse 和两份自有明文输入已移除。独立审查 PL1 发现异常路径未删除输入，已修复并加入负向工程测试；不靠清空全部应用数据遮盖问题。

无扩展产品 `cf7d84cd0fae29f2bfed3431e45eaa717ec7e02a1c095281a2b6187b13ad8e2c`、测试 `dd543742ab410618c9f2b083be11afc7f5a784a376b7b42ed8e37ea9b688a607`：实际 DEX 无扩展运行时、资料存储协调器或 GitHub 适配器实现；App65项及 lint 通过。`without-profile-offline` 在无线电关闭、无默认网络下执行本地17业务、1隐私诊断及冷启动通过，总218.94秒；前后离线检查、网络控制恢复、健康及进程清理通过。离线检查点不等于连续抓包。

## 证据边界与复现

- 使用公开测试种子、公开 octocat；观察器保留真实客户端安全配置、只观察真实返回。QR 为生成像素经生产解码，再从相机分析回调边界送入 UI；没有物理摄像头扫描。
- 覆盖响应已到、写回等待时锁定；没有覆盖网络响应本身在锁定后才返回、退出/切换身份、真实改名或双 Android 资料刷新。
- `/zen` 只验证账号客户端真实 TLS 连接关闭，不是公网账号业务协议或部署验收。真实本地 TCP 单测与真实公网 TLS 设备测试分别记账。
- 独立窗口为限定只读对抗性审查，不是认证、全仓无缺陷证明或远端 CI 执行。新增手动 `profile-live.yml` 要求明确开启公网请求。
- 初始系统崩溃、账号关闭负向对照及无扩展编译失败均保留。历史11-03交付包未改写。最终源码与产物关联以本阶段 `candidate.json`、校验文件和构建日志为准；源码归档不自动等于独立新环境构建通过。

```powershell
. ./scripts/dev.ps1
python scripts/android_emulator_tests.py --avd xallor_regression_diag --suite http-close --allow-public-github --gpu host --memory 2048 --cores 4 --reset-test-data --output evidence/NEW-http-close
python scripts/android_emulator_tests.py --avd xallor_regression_diag --suite profile-lock --allow-public-github --gpu host --memory 2048 --cores 4 --reset-test-data --output evidence/NEW-profile-lock
```

只在专用可重置模拟器上运行；先生成实际后端 classpath。无扩展离线需分别构建对应 APK，再运行 `--suite local --offline`，不能借用默认变体结果。


## 显式依赖后的当前默认候选

恢复构建成功（6m48s）；实际产品 `f4614253d54e0806769e0510240cddc2ec30b2409f5ecfd59caca118a57c722a`、测试 `7523a9196e95f15995c40530f4819da07443e0d68d63b430253bd1e079585465`。与前一启用包相比两个DEX变化，测试APK的ZIP内容相同但签名摘要不同，因此用当前包独立重跑全部五组；未直接继承旧候选。

| 目录 | 实际总耗时 |
|---|---|
| restored-http-close | 72.89秒 |
| restored-profile-lock | 118.81秒 |
| restored-account-ui | 129.86秒 |
| restored-auth | 161.2秒 |
| restored-local | 235.98秒 |

上述五组均通过JUnit、系统健康与自有资源清理。App65/provider11项恢复构建实际执行通过；相同account-client源码此前16项通过，合计92项定向结果，不是全模块新跑。Python107项、lint0错误18警告、当前APK95依赖/10许可正文、16模块静态边界及3份workflow语法通过，远端未运行。
