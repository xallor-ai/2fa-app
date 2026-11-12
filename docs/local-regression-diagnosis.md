# 本地回归：剪贴板与权限弹窗诊断

2026-11-11。原始17项回归15通过/2失败保持原记录，见 `evidence/automated-local-2026-11-11/REPORT.md`；本阶段证据位于 `evidence/local-regression-diagnosis-2026-11-11/`。没有改产品写入逻辑、跳过敏感标记或增加原权限等待期限；当前产品APK始终为173def…。

## 剪贴板的具体原因

加入只读观察器后，同一173def…产品和e6181a…诊断测试包：无窗口API30/4核环境下17项和冷启动通过；有窗口时复现敏感extras消失。事件显示先有xallor所有者、extras存在且sensitive=true，随后相同文本被“host clipboard”所有者替换、extras消失。两次描述读取并非原子快照，因此不以单次混合读判断写入；以相继的独立change事件、文本相等布尔值和后续两个描述均为host记录为证据。

这与[Android 11 ClipboardService桥接代码](https://android.googlesource.com/platform/prebuilts/fullsdk/sources/android-30/+/refs/heads/androidx-room-release/com/android/server/clipboard/ClipboardService.java)一致：宿主更新会创建新的host clipboard条目，不带应用extras。应用写入前设置标记的方式符合[Android官方指导](https://developer.android.com/develop/ui/views/touch-and-input/copy-paste)。该标记是隐藏敏感预览的提示，不是额外的读取权限或加密保证，见[API契约](https://developer.android.com/reference/android/content/ClipDescription#EXTRA_IS_SENSITIVE)。没有把模拟器桥接覆盖归因为应用未设置标记，也不声称能防止其他写入者重写剪贴板。

同一干净诊断AVD、同一冻结包、4核/2048MiB/有窗口/SwiftShader下：`fresh-fixed-isolated-copy`在关闭宿主共享时完整复制链路与冷启动通过；恢复原共享后，`fresh-shared-copy`再次在原敏感断言失败。覆盖验证码周期边界、URI/PNG、删除回调不写剪贴板及撤销，未移除断言。更早旧AVD的隔离尝试遇到启动前SystemUI ANR或IME前置条件失败，均未计复制通过，原日志保留。

## 测试环境控制

当前SDK37.2.13不支持网上常见的no-clipboard-share启动参数，实际命令被拒绝，未假定生效。Qt通用配置键由[官方模拟器源码](https://android.googlesource.com/platform/external/qemu/+/d92062968c9fb8cb4c9afa5a70f7422be16f64d3/android/android-emu/android/skin/qt/qt-settings.h)及本机现有Windows注册表值核对。

`--visible --clipboard-sharing isolate`仅在Windows且无其他模拟器运行时临时关闭现有Qt共享值，保存原值及注册表类型，模拟器结束后恢复；未知格式、进程查询失败或外部可观察更改均拒绝覆盖。默认preserve不写宿主设置；Linux CI无窗口运行不需要此控制。它是模拟器测试环境隔离，不是产品修复，也不能用它宣称共享开启时仍能保留extras。

## 权限弹窗的证据边界

历史日志中的同一GrantPermissionsActivity于06:45:27.485请求创建，06:45:51.578才返回onCreate回调，相差24.093秒；测试框架06:45:46.606已经启动EmptyActivity清理。原断言等待15秒时，该次系统权限窗口未及时完成启动。生命周期观察已单独提取并绑定源日志哈希；不据此声称具体CPU/内存/图形根因已修复，亦不推断所有OEM表现。

当前无窗口17项及有窗口共享开启对照中的真实拒绝/授权/相机收帧流程均通过；新诊断代码在有窗口/2核/共享隔离条件下17项也通过，权限15秒预算及真实点击均保持。没有使用shell授予权限。测试辅助只选择AOSP/Google测试镜像的系统权限包；缺失或不消失时保存脱敏窗口结构和目标包权限状态，不能只因诊断失败而替换原失败谓词。

## 诊断隐私与剩余工作

剪贴板观察器不记录文本、OTP、URI、原始标签或内容摘要；摘要只在内存比较，关闭后销毁并拒绝晚到事件。独立审查指出新窗口树原样落盘有P2风险，已改为写盘前仅保留结构/ID/状态、去掉text/content-desc等内容；宿主收集端对旧测试包也执行过滤并记录转换后的摘要，原始内容不写入宿主导出文件。新增真实窗口正向控制与脱敏检查会单独计数，不冒充产品业务用例。

`final-local-2core`实际通过17项业务、1项独立真实窗口脱敏检查及force-stop冷启动；业务/诊断346.17秒，总468.34秒。脱敏正向控制先确认实际窗口含非空内容字段，导出后内容字段为0、保留84条位置字段，原始树未落盘。产品仍173def…，测试为fb2b374d…；实际API30 AOSP/SwiftShader/两核/2028600KiB，非root、系统健康和自有AVD/ADB停止、Qt原值/类型恢复均通过。App57项结果复用已有Gradle报告，lint0错误17警告；不声称这57项在本阶段全部重跑。

独立审查又发现两项异常路径P2：设置阶段读回不符时回滚可能覆盖外部修改、传输Base64失败时原负载写入invalid绕过脱敏。已将启动回滚也改为比较当前所有权，外部/不可读值不覆盖；失败传输/PNG仅落错误类型和字节数，拒绝原始或编码内容。54项工程测试通过，包括这两项反例。注册表读/比较/写不是跨进程原子事务，不宣称阻止所有未来并发写入。

默认无窗口最终首次运行出现新的夹具失败：选择“粘贴URI”后，合并语义树中的可编辑URI字段尚未就绪，17项为16通过/1失败（原剪贴板和相机流程均通过）。原报告保留为`final-default-headless`；`uri-readiness-analysis.json`绑定失败。仅在`UndoUiTest.addFixture`增加有界前置等待，要求下拉消失、合并树中唯一可编辑字段可见/启用并真正聚焦后输入；没有使用未合并节点绕过，也没有增加原10秒撤销期限或重试业务动作。

修订后`final-ready-headless`通过17项业务+1项诊断隐私检查及force-stop冷启动，业务/诊断233.75秒，总337.55秒。产品APK为`173defd6f95793d189dfbce21898afd4b0e962fe2d1ea6520d187053f41291be`，测试APK为`eff51b1c5ac31b99dbe23428908f444c71ad3524ed50bdf1dbc50b3e6f2264b8`；API30/host图形/四核/2048MiB请求、应用锁关闭。系统健康、自有AVD/ADB停止均通过；默认preserve未改宿主共享设置。两核结果使用前一测试APK，不能称为同一最终包跨环境重跑。

系统ANR样本不算成功，测试环境稳定性仍需T11跟进，原历史失败也不被新通过覆盖。真实设备、外部输入法/接收应用、剪贴板进程终止和应用锁组合仍保留各自待验范围。
