# Android 测试资源治理（be4334b，2026-11-17）

本文件保留阶段执行轨迹，旧轮次的“尚未完成”只适用于其冻结候选。当前有限闭合清单以[11-18 资源审查](2026-11-18-resource-governance-closure.md)为准，云恢复全部组合及分窗口核验见[24 组合矩阵](2026-11-18-cloud-recovery-matrix.md)。

范围是现有 Android 账号测试夹具和资源传输；产品逻辑不变。公共资源层已阶段性覆盖账号、并发、双设备、同步强杀和恢复 backup 路径；剩余 cloud-after失败边界、旧 runner/ReverseLease全量迁移和在途矩阵仍未闭合，不能把阶段性通过写成全量工具治理完成。

## 本轮变更

- `scripts/android_test_resources.py` 提供受限 `Device`：仅允许明确的 debug/driver package 和 `files/` 路径；输入经 base64 stdin 传输，写入唯一临时文件后原子移动，设备端 SHA-256 与发送字节核对；读取同样限额和哈希校验。reverse 创建后再次读取 exact pair，删除前后核对所有权；替换映射拒绝清理。
- `OwnedEmulator` 保留 `OwnedProcessTree` 的出生时间/观察子树语义；tracker 构造失败只停止原始Popen句柄并返回 stopped=false，绝不宣称未知子进程已清理。`android_emulator_tests.py` 已接入该共享 owner，同时保留 hostBefore/hostAfter、await_host_clear、诊断和收尾门禁；其余直接启动 ADB instrumentation/helper 的旧 runner 仍在分阶段迁移。
- 自动同步测试的输入和结果改用 app 内部 `files/`；测试类改用 `context.filesDir`。脚本新增 `--suite auto-sync` 转发到既有 `--auto`，没有新增产品测试旁路。
- `BackendFixture.close()` 现在输出 `backend-receipt.json`，按观察到的进程树记录 stopped/descendant/cleanupErrors，并区分主停止失败和清理失败；运行目录中的 `input.json` 删除范围明确，数据库仍作为本地证据，不宣称已对外发布或自动删除。
- 后端 JVM 的 owned tree 不再要求必须存在 child process；root 已被本 runner 直接拥有时可通过，实际 descendants 仍按 birth-time 记录。此前 password/sync-enabled/before/legacy 业务成功但 `backendStopped=false` 的 186.25s 假阴性已保留，修复后重跑通过（324.81s），并补齐 damaged/missing（339.64s/319.61s）。
- `android-concurrent-tests.py` 的 `Device.start/close` 已接入 `OwnedEmulator`，二进制 push/pull 和 reverse 也在真实启动路径使用共享 `Device`，保留业务阶段/双设备流程；设备 receipt 同时保存原业务清理与出生时间观察结果。独立窗口离线复核40项通过，并有真实双 AVD edit-delete 验收；范围不扩大为完整并发/在途矩阵。
- `android-two-device-tests.py` 的每个 phase 也接入 `OwnedEmulator`、共享 Device 的 hash 传输和 reverse lease，保留 phase health/诊断、两台 AVD 的顺序和 host 聚合；独立双AVD顺序五阶段已通过，范围不含同时在线/在途强杀。
- 旧通用入口的 delete-inflight before-lock/after-lock 已在 `xallor_regression_diag` API30 专用 AVD 各通过一轮（118.78s/109.66s）；两轮均有 systemHealth、OwnedProcessTree descendant、hostBefore/hostAfter 和 ADB cleanup receipt，原始 receipt 分别保留在 `evidence/local/governance-delete-inflight-before-2026-11-18/receipt.json` 与 `evidence/local/governance-delete-inflight-after-2026-11-18/receipt.json`。该证据只闭合删除在途两种切点，不代表同步/恢复完整在途矩阵。
- `android_emulator_tests.py` 接入共享 `OwnedEmulator` 后重新实跑 delete-inflight before-lock（112.08s）通过，receipt 保留在 `evidence/local/governance-delete-inflight-before-owner-2026-11-18/receipt.json`；证明迁移后的 owner 在真实 AVD 上仍保留 descendant、host 和 ADB 收尾门禁。
- 独立窗口随后用 e5f8b6d 候选在 `xallor_ui_api30` + `xallor_manual_api30` 顺序冷启动运行 seed/recover/delete/verify/password 五阶段，5/5通过、0失败、总534.47s；真实CIO/SQLite/SMTP、每phase systemHealth、OwnedEmulator receipt、reverseRemoved、backend/ADB清理均通过。范围仅顺序冷启动，不代表同时在线并发、在途强杀、真机、公网TLS或release。
- `android-sync-crash-tests.py` 已改用 `BackendFixture` 的进程树/receipt生命周期，保留真实响应暂停、force-stop、重启重放业务断点；独立窗口修复runtime ownership后运行 `sync-crash-02` passed、144.62s，迁移后又以共享 owner 重跑通过、104.58s，真实晚ACK重放/当前同步状态/OwnedEmulator/BackendFixture/ADB cleanup通过。最新 receipt 保留在 `evidence/local/governance-sync-crash-owner-2026-11-18/`；首次WinError183 pretest仍保留。
- `android-account-http-tests.py` 与 `android-profile-lock-tests.py` 的 reverse 创建/删除已改用共享 ScopedDevice ownership；本轮py_compile与独立离线40项工具测试通过。account-ui-04 已按新候选完成真实验收；profile-lock-03 进入业务后受公共 GitHub 403 阻断，保留该外部边界。
- account HTTP runner 以空runtime ownership修复后，独立account-ui-04通过4项/62.0s（外层150.47s），真实注册/密码/邮箱/恢复/持久化/冷进程与两项生命周期边界通过；BackendFixture receipt、OwnedEmulator、reverse、host/ADB清理均通过。旧account-ui-03 WinError183仍保留。
- 并发离线/重连阶段的 reverse remove/re-add 也已改用共享 ScopedDevice；当前受治理 account/profile/concurrent/two-device/sync-crash/recovery 路径均通过共享 ownership，剩余直接 `reverse --list` 仅用于只读验证。
- 并发 runner 的 BackendFixture 也已统一接入，删除其重复的 JVM 启动/停止代码；离线工具测试和 py_compile 通过，独立 `independent-concurrent-01` 的真实 edit-delete 回归已通过；仍不扩大为完整并发/在途矩阵。
- delete crash/inflight runner 的宿主 instrumentation/helper 停止也已统一为 `OwnedHostProcess`，保留 force-stop 作为业务故障注入；离线 delete/资源测试与py_compile通过。
- profile-lock 与 recovery-crash 的 file-gate helper 也已统一为 `OwnedHostProcess`；本轮离线工具测试扩展到30项并通过。recovery backup before/after 已独立通过；profile-lock 仍受公共 GitHub 403 外部条件限制。
- profile-lock-03 已启动真实业务但公共 GitHub 请求返回403，随后业务 barrier 超时；resource/BackendFixture/reverse/PIN/ADB/host 清理全部通过。该结果属于外部公共接口条件，不能计为产品通过或工具清理失败，原始 evidence 保留。
- 1b03f68 的独立窗口复核通过：两脚本 py_compile，跨5个测试模块40项离线测试全通过；范围仅mock/编译，不冒充真实profile/recovery设备验收。
- `android-account-http-tests.py` 也已统一使用 BackendFixture，删除重复的 JVM harness 启停流程；本轮 py_compile 与离线工具测试通过，account-ui-04 已完成真实验收，profile-lock-03 的公共 GitHub 403 外部边界仍保留。
- `android-recovery-crash-tests.py` 现通过共享 Device 的 reverse ownership 和 `read_private` 显式只读 `no_backup/active-vault` 路径，所有写入仍限 `files/`；独立API30 backup source before/after两轮 passed（129.66s/139.36s），真实FileChannel gate、force-stop、冷进程、新Keystore/SAF、测试PIN与清理均通过；cloud before与after-03也限定通过，after-01/02失败保留，完整cloud矩阵/高OS/真机仍未验收。
- 共享 owner 迁移后重新运行 backup/after/legacy 代表路径通过（95.48s）；receipt 保留在 `evidence/local/governance-recovery-after-owner-2026-11-18/`，包含 file gate、PIN、备份清理、BackendFixture、ADB 与 host 收尾。
- 同一独立窗口完成 cloud recovery/password、sync disabled、before cut 一轮，passed 186.26s；真实 BackendFixture、云密文保护、quiet window 34.933s、FileChannel gate、force-stop/冷进程、OwnedEmulator、PIN/ADB/backend cleanup 全部通过。cloud after-01/02 按同一冻结参数执行均失败：第一次在after-activation barrier前 instrumentation结束（223.84s，pins=3），第二次断言失败（151.33s）；两次receipt passed=false但清理全部通过，原始目录保留。随后 after-03 诊断候选通过，证明该候选的 after-activation 等待路径可走通；历史失败仍保留，完整 cloud-after 矩阵尚未接受，不放宽断言或覆盖失败。
- 追加代表组合 `damaged + email-recovery-key + sync=disabled + after` 在 API30 专用 AVD 通过（153.7s）；receipt 显示 cloud/backend、FileChannel gate、PIN、ADB 与 host 清理均通过，原始目录为 `evidence/local/governance-cloud-after-damaged-email-off-2026-11-18/`。该项只扩大代表性覆盖，不替代 24 组合完整矩阵。
- 同一维度的 `legacy` 与 `missing` selector 也分别通过（139.5s/141.64s），receipt 保留在 `evidence/local/governance-cloud-after-legacy-email-off-2026-11-18/` 与 `evidence/local/governance-cloud-after-missing-email-off-2026-11-18/`；三种 selector 的 after 代表覆盖已闭合，仍不替代其余 method/sync/cut 组合。
- `password + sync=enabled + after` 的 `legacy`、`damaged`、`missing` 也分别通过（111.17s/99.5s/111.92s），receipt 保留在 `evidence/local/governance-cloud-after-legacy-password-on-2026-11-18/`、`evidence/local/governance-cloud-after-damaged-password-on-2026-11-18/` 与 `evidence/local/governance-cloud-after-missing-password-on-2026-11-18/`；该维度 after 三种 selector 已完成，仍不替代 password/sync-enabled 的 before 或完整 24 组合矩阵。
- `password + sync=enabled + before` 的 `legacy`、`damaged`、`missing` 在后端 root-only receipt 修复后通过（324.81s/339.64s/319.61s）；retry receipt 保留在 `evidence/local/governance-cloud-before-legacy-password-on-retry-2026-11-18/`、`evidence/local/governance-cloud-before-damaged-password-on-retry-2026-11-18/` 与 `evidence/local/governance-cloud-before-missing-password-on-retry-2026-11-18/`。原始假阴性目录不被覆盖。
- before 维度的 `legacy`、`damaged`、`missing` 也分别通过（145.17s/133.7s/158.0s），receipt 保留在 `evidence/local/governance-cloud-before-legacy-email-off-2026-11-18/`、`evidence/local/governance-cloud-before-damaged-email-off-2026-11-18/` 与 `evidence/local/governance-cloud-before-missing-email-off-2026-11-18/`；该方法/同步开关的六个 selector×cut 组合已完成，仍不替代 password、sync-enabled 等维度。
- 增加脱敏 timeout 状态诊断并重编 test APK 后，cloud recovery after-03 通过（104.77s）：云密文/账号root/session、旧密文保持、force-stop后冷进程、同步继续、PIN/OwnedEmulator/reverse/backend/ADB cleanup均通过，PID 2183→2529；新androidTest SHA `02bf32ca…`。after-01/02失败仍保留，未覆盖。
- 同时在线双 AVD `independent-concurrent-01` 的 edit-delete 场景 passed、286.33s；真实冲突/编辑/删除/重连、双设备、BackendFixture、OwnedEmulator、ADB/host清理通过，范围不含在途强杀。
- cloud recovery after 曾执行一轮，instrumentation 在预期 barrier 前结束，receipt passed=false、cleanup/PIN/ADB/backend收尾通过；原始失败保留在 `independent-cloud-recovery-after-01`，不以 before 结果覆盖，也未扩大为产品失败结论。

## 证据与边界

资源层 UT 7 项通过，覆盖私有路径、二进制/hash、唯一临时文件、primary failure 不被 cleanup failure 覆盖、reverse ownership 和 tracker 失败；失败日志与绿色日志均留在 `evidence/local/governance-resources-2026-11-17/`。旧 auto-sync-01 在迁移前因 API30 外部目录 permission denied、native0 失败，保留为 pretest 错误，不改写。

独立窗口已使用产品SHA `12cfad39…`、新androidTest SHA `49f5ac85…` 串行完成 auto-sync-02/account-ui-02/architecture-02/lock-sync-02。四轮共12项，0失败；真实后端、冷进程、故障注入、系统PIN、OwnedProcessTree、host前后和私有ADB清理均通过。原始receipt/摘要/哈希见 `evidence/local/governance-sync-2026-11-17/independent-four-suite-summary.json`。这证明账号测试候选的资源迁移边界，不代表其他并发/双设备/崩溃脚本已迁移。

尚未完成：同步/恢复在途强杀和剩余直接启动 instrumentation/helper 的 runner 生命周期统一仍需独立验收；cloud after 已在诊断候选中通过，初始失败边界仍保留。受治理路径的ReverseLease迁移已完成并有独立离线40项验证；`no_backup/active-vault` 已有单独只读策略，不能放宽为任意路径。

同步强杀首次新候选在业务前因runtime-test双重拥有失败；修复后sync-crash-02真实通过，两个receipt均保留。after-01历史失败摘要与after-02/03并列保留，不代表只执行过一次。
