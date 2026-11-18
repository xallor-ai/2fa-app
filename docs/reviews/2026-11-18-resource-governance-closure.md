# 测试资源治理闭合审查（2026-11-18）

范围为现有测试工具的所有权、失败处理、职责划分及证据一致性；不增加客户端或产品功能。本文取代“所有 Popen 尚需统一”等无明确终点的描述：直接启动进程可以保留，必须证明有界关闭、失败传播和准确回执。

## 修复与对应反例

| 要求 | 当前实现与验证 |
|---|---|
| 根身份与子树证据 | `OwnedProcessTree` 要求已观察 root 出生时间；backend JVM 可无 child，emulator 必须观察 descendants。新增负例拒绝 root 未观察/空树，真实 root-only 子进程停止正例通过；PID 复用及 peer 拒绝测试保留。 |
| 后端清理失败传递 | `BackendFixture` 即使 root 已退出仍关闭观察子树；tree false/remaining/errors 进入调用方 errors，不能只写失败 JSON。对应 tree 返回 false、不抛异常的负例。 |
| 被拒绝目录保护 | 只有取得空 runtime 所有权后才允许删除本轮 input；非空目录拒绝后 close 保留原始字节。未创建进程时不伪造 tracker 错误。先红后绿的反例覆盖。 |
| 并发异常清理 | 后端 close 放入 finally；AVD 发现/业务异常不再跳过 JVM 和 input 清理。启动异常 UT 检查原异常对象、close 调用及失败摘要。 |
| 两设备摘要与主异常 | phase 无条件关闭 owner；最终必须 backend stopped 才能发布成功摘要。双重启动/清理失败以 add_note 保留原异常；tracker 初始化失败仍关闭 owner 并写失败 phase receipt。 |
| reverse 获取与释放 | `ReverseLease` 共用于 debug/scenario 与独立 release driver，创建用 `--no-rebind`，exact pair 读回后才拥有，删除后核验消失并清除 ownership。lost reply 保留 uncertain，只观察、不认领或删除 peer。 |
| release 异常升级 | environment tracker 失败、production backend、native instrumentation 在 terminate 失败/超时后仍有界升级。原业务异常、后续诊断、TLS/SMTP 和“未停后端保留 secret”门禁保留。定向 21 项 UT 通过，另有 27 项独立交叉复核。 |
| 普通共享 harness | `Device`、命令和 host stopper 从并发 CLI 提取到 `android_test_harness.py`；sync/recovery 使用普通 import，入口只负责编排。push/pull 统一受限 ScopedDevice，移除未启动时的 raw ADB fallback。接线后独立全量 302 项及 sync-crash/cloud-reset 真实回归通过，原始产物单独记账。 |
| 死代码 | 删除 generic runner 不可达 process fallback、two-device 不可达 base64 transfer、仅 rethrow 的包装和 account HTTP 未使用 classpath 读取；有效 PNG/hash、host health、原子恢复、业务断言保持。 |

状态：本次有限闭合清单已实现并完成独立验证。该结论针对测试资源治理，不替代整套产品发布验收。

## 验证分账

- 云恢复 [24 组合矩阵](2026-11-18-cloud-recovery-matrix.md)：主窗口执行 15 组，独立窗口逐项核验其原始产物，并独立执行其余 9 组。冻结资源基线 `8e137a9`；不冒充最终工具接线候选的运行结果。
- 独立窗口在 `8e137a9` 执行全量 Python UT：278 项，277 通过、1 项主机无 symlink 权限跳过。此结果早于新增的 backend/concurrent 负例和最终普通 harness 接线，不能继承作最终绿灯。
- 资源集候选 `9901419`：独立全量 Python UT 302 项，301 通过、1 项主机 symlink 权限跳过（56.273s）；compileall、diff 检查通过。日志为 `evidence/local/independent-resource-final-2026-11-18/independent-all-tests.log` 与同目录 exit、skip-verification 文件。同一冻结候选的 API30 sync-crash 通过（88.64s），双 AVD cloud-reset 通过（343.06s，双端同时在线153.02s）。两个进程退出码均0；后端/模拟器出生时间、root/descendant、PIN/reverse/ADB与系统健康门禁全部通过。汇总为 `evidence/local/independent-resource-final-2026-11-18/independent-final-review.json`，原始目录分别为 `sync-crash/`、`cloud-reset/`。
- 最终源码候选 `67148a5` 仅删除 sync-crash 的重复 server.log 打开句柄，由 BackendFixture 独占日志。独立再次执行全量302项（301通过/1相同权限skip，69.514s），并重新实跑 sync-crash（96.41s，exit0）；新日志为同目录 `independent-no-duplicate-log-all-tests.log`、`sync-crash-no-duplicate-log/` 及对应 exit 文件。cloud-reset 与共享资源源码相对9901419未变，不重复冒算343.06s为新执行。
- Android 核心/账号客户端、provider tests、Debug/AndroidTest 构建、lint 和 server classpath 的既有 Gradle strict 成功独立保留；本轮 Python 工具重构没有改产品 APK 或其协议。

- 仓库源码边界、依赖策略与 actionlint 检查通过，原始报告在 `evidence/local/governance-resource-closure-2026-11-18/`。静态依赖检查没有传运行 inventory，不宣称本次重新匹配全部运行时制品。
- cloud-reset 的152次只读 reverse 观察包含14次 control 保留/held 缺失，并观察到 held 与 control 同时恢复；不是只用最终列表推断中途断网。

独立 reverse 只读观察器在 runner 私有ADB退出后的一次轮询触发了同私有端口的自动重启；审查窗口核对精确command与出生时间后，仅停止该观察器产生的私有server。原 runner ADB PID 的停止回执仍原样保留，额外观察器清理单独记账，不隐去也不归因产品。补充报告在同目录独立最终审计。

## 限制与保留

ADB reverse 不提供 compare-and-swap 删除，exact pair 不是跨未知第三方的绝对独占证明；测试仍要求专用 AVD 和私有 ADB 服务。不得因 tuple 相同认领 uncertain peer，也不使用全局 remove-all。

完整产品 release、真机/生物识别、高 OS、公网 SMTP/TLS 和远端 CI 执行不由本工具治理证明。profile-lock 的公共 GitHub 403、cloud after-01/02、auto-01 目录拒绝、backend root-only 假阴性继续保留；后续成功不改写失败。多端 UI/完整 SDK 新特性仍按用户决定延后。

原始 evidence 目录包含本地测试运行数据并受 Git 忽略；源码交付不携带数据库、密钥、凭据或工作站环境。历史治理说明见 [11-17 资源治理](2026-11-17-test-resource-governance.md)。
