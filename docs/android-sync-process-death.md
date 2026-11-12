# Android 上传在途进程终止

本专项对应T02中的“服务端已提交，本地尚未确认”窗口。2026-11-11在API30实际通过，证据为`evidence/sync-process-death-2026-11-11/attempt1/`；不继承先前冷启动或JVM中止测试的通过结论。

## 真实边界

1. 专用API30模拟器通过原生UI添加公开夹具、登录真实本地CIO/SQLite后端，等待初次同步完成。
2. 测试类路径中的代理只暂缓下一笔真实PUT响应，不修改请求、密文或业务结果。Android通过详情UI修改名称。设备测试用真实Keystore解包后重读本地加密journal，记录pending操作ID、预期版本及完整请求摘要；不导出请求正文、令牌密钥或会话。
3. 宿主确认代理已取得200回执、尚未写出，本地仍pending，SQLite实际快照和唯一回执已经提交同一操作，再执行目标debug应用的force-stop。宿主Python继续运行，Android目标instrumentation必须被中断且不能有成功标记。
4. 应用PID消失后才释放响应；以新的instrumentation/应用PID重新打开。正常同步应重发原操作/原请求，取得相同回执，清除本地pending。最终本地完整字段、真实密钥、稳定ID、journal基线和SQLite快照一致；云端revision及回执条数不能因重发再增加。

强杀前、强杀后、启动新进程前分别采集代理审计，原操作都只能有一次PUT。第二次相同请求的审计序号必须严格大于启动前边界；不能把旧进程的两次请求当成新进程重发。

预期中断独立记录，不计为成功业务测试。只有两个正常阶段、实际中断边界、重发、持久化、系统健康与全部自有资源清理都满足，整体才通过。系统ANR/crash事件仍拒绝验收；不会清日志、重置时钟或在失败后重启同一运行掩盖问题。

## 运行

```powershell
. ./scripts/dev.ps1
./gradlew.bat :app:assembleDebug :app:assembleDebugAndroidTest :server:deviceHarnessClasspath --no-parallel --max-workers=1
python scripts/android-sync-crash-tests.py --avd xallor_regression_diag --gpu host --reset-test-data --output evidence/local/sync-process-death-attempt1
```

需要未运行的`xallor_`专用AVD与全新输出目录。脚本只重置指定模拟器的`com.xallor.app.debug`；后端和ADB使用自有进程/端口。`runtime-test`含临时数据库和认证夹具，不能作为可分享证据或CI上传内容，退出移除输入文件。只读SQLite观察器不进行业务写入。

该场景应用锁关闭，单Android、debug、loopback测试SMTP；不是恢复原子选择记录切换、断电、真实设备、系统锁、release或全T02验收。对应恢复前/后切换中止仍需另行补充。

## 本次结果及独立审查

- 真实设备总172.08秒：两个正常阶段各1/1，以及一个必须实际结束为`Process crashed`的中断阶段；该中断不计为成功测试。API30 AOSP、host图形、四核、实际2028176KiB，非root。系统健康、自有AVD/后端/ADB和reverse清理均通过。
- 切断前代理已取得200回执、未写出，准备后6656毫秒时最后核验；总暂缓8368毫秒，目标PID消失后才释放。原操作在审计序号9提交；新进程启动前仍为9，新进程重发为11。完整请求摘要相同，服务器revision始终2、实际快照密文摘要及唯一回执不变；本地重开后的pending为空、基线为2、两条令牌字段与稳定ID保持。
- 产品APK为`173defd6f95793d189dfbce21898afd4b0e962fe2d1ea6520d187053f41291be`，测试APK为`ee59aff420ae9aa32af544e886793a12faa20810a2af626fcde9645e4b02dc1d`。本轮未改产品main代码；不能把新增测试包说成已重新执行完整本地17项。
- 代理真实HTTP测试3/3；Python工程测试57/57，包含旧进程重复写入不能冒充重发的反例；debug/test构建和lint通过（0错误17警告）。CI新增独立作业，真实actionlint通过，远端未执行。
- 独立桌面窗口首轮指出目录参数错误和重发归属不足两项P2，均已核验修正。后续限定审查重跑纯数据3/3并拒绝原反例，未确认新增P0-P2；它没有运行设备，不是整仓安全认证或helper冻结隔离证明。报告和输入SHA清单保留在本阶段证据中。
