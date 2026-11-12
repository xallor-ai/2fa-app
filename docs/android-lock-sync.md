# 应用锁与账号自动同步的组合验证

本套件把系统PIN、原生UI、AndroidKeyStore、真实保险库和账号文件、正式同步调度器及本地CIO/SQLite服务连起来。只使用专用模拟器和临时账号；不涉及用户的真实令牌或手机凭据。

## 验收行为

1. 开启应用锁，通过系统PIN创建令牌，原生密码登录后自动上传。
2. 测试代理转发真实服务请求，仅暂缓一条已从真实后端取得的同步head响应。添加第二条本地令牌后进入后台，验证界面数据、账号身份/解密状态和恢复材料被清除。
3. 释放暂缓响应，再由独立正式HTTP会话修改第一条远端令牌。保持后台至少32秒，超过生产30秒轮询周期；服务器同步请求计数不增加，账号与保险库密文逐字节不变。
4. 返回应用取消系统PIN，令牌仍不可见、会话仍关闭、密文不变；再成功认证，身份恢复且自动合并远端修改与本地未上传条目。独立HTTP客户端解密实际远端快照复核，不仅断言UI数量。

这是一台Android和一个instrumentation内HTTP peer，不代表双Android同时在线。网络取消可能直接关闭连接；“释放旧响应后无状态变化”不证明客户端一定执行了不合作的旧回调。测试不替代进程强杀、物理生物识别、公开TLS或真实邮箱投递验收。

## 结构与执行

`HeldHeadProxy` 与受控接口均在 `server/src/test`，正式服务不包含该延迟入口。其独立JVM集成测试验证真实CIO/SQLite响应在释放前被阻塞、无关HTTP请求仍可完成、释放后的状态码和正文与直连一致。`LockedSyncFlowTest` 执行Android流程；Python外层借用 `TestCredentialLease` 建立并清理本次公开PIN，绝不提供旧PIN去替换已有凭据。内层脚本拥有临时后端、ADB reverse映射和公开夹具，外层继续负责系统健康和模拟器/隔离ADB退出。

```powershell
. ./scripts/dev.ps1
./gradlew.bat '-Pkotlin.compiler.execution.strategy=in-process' --max-workers=1 --no-parallel :server:test --tests com.xallor.server.HeldHeadProxyTest :server:deviceHarnessClasspath :app:assembleDebug :app:assembleDebugAndroidTest
./gradlew.bat --stop
python scripts/android_emulator_tests.py --avd xallor_api30_aosp --suite lock-sync --gpu host --memory 1536 --cores 4 --reset-test-data --output evidence/local/lock-sync-new-attempt
```

输出必须是新空目录。`flow/backend/instrumentation.log` 与 `device.json` 记录实际业务检查；失败时保留阶段/状态诊断，不记录密码、种子或会话令牌。`flow/summary.json` 叠加PIN与锁屏控制恢复结果；最外层 `receipt.json` 记录系统ANR/crash和自有进程清理。内层业务通过不覆盖外层健康失败。

当前实现和执行证据见 `evidence/lock-sync-2026-11-03`，以每轮终态为准。API30 CI配置为SwiftShader，远端运行结果需要单独验证；本机host图形的结果不自动覆盖它。

2026-11-03：默认应用479933…、测试6c52de…在API30 host四核通过1/1（60.032s）。两次真实PIN、后台32015ms无新同步请求/密文不变、取消保持关闭、解锁自动合并的完整断言均通过；PIN/锁屏控制、临时服务/反向映射和自有AVD/ADB清理及系统健康通过。原测试固定导航误滚动失败与两核启动SystemUI ANR均保留，不将调整测试方法或模拟器参数声称为产品修复。
