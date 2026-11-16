# 同步执行器与真实传输

`core:sync/SyncRunner` 执行一轮有界的同步协调，`core:account-client/AccountSyncRemote` 将其连接到正式 HTTP 客户端。它们已经用于真实服务集成测试，并接入[持久化冲突草稿和确认](merge-review.md)；Android 账号控制器的进程内调度与[冲突界面](android-conflicts.md)已接入，不能把本模块当作用户已经可以自动换机恢复的证明。

## 责任与执行顺序

执行器不拥有根钥、存储或网络客户端，不启动线程、轮询或睡眠。宿主在后台串行调用，提供账号根钥、当前时间、任务取消检查，以及可取消的网络执行器。账号 refresh 仍由宿主串行处理和持久化，不在网络适配器内隐式重试。

1. 同步关闭直接返回，不创建网络请求；重置待确认直接暂停。根钥账号必须与本地绑定一致。
2. 拉取云端 head 并提交已观察版本。generation/epoch 变动、版本倒退或服务要求确认时，保留本地和队列并停止，不自动重建云库。
3. 首次云库未启用且没有重置要求时，用根钥管理证明授权；已有云库的新会话在写入被拒绝授权后，可授权并重发同一请求一次。授权请求不携带根钥或恢复码。
4. 优先重试已持久化的未知结果请求。操作 ID、expected 版本和密文不变。确认只推进该请求对应的基线，后续本地编辑保留并由下一轮处理。
5. 没有队列且当前本地修订已追上本轮观察版本时，不重复下载或上传。否则下载、解密、投影并三方合并；撤销窗口未结束则等待。
6. 发现字段冲突或独立导入的重复凭据时原子保存来源与稳定计划 ID 后返回待处理，不选择一侧、不上传候选结果。分步选择持久化，只有明确确认后执行器才尝试原子提交；本地或云版本改变使旧草稿失效并重新计算。
7. 合并等于远端且无队列时采用受事务保护的快进。其他结果先原子保存本地合并结果和精确请求，再发送。CAS 拒绝只在下载到严格较新版本并合并后替换旧请求；持续竞争返回重试，不无限占用线程。

每次外部调用前后检查任务代次；本地修订竞争由存储提交门拒绝，交给下一轮重新计算。`ensureActive` 不能代替取消阻塞 I/O：宿主还须立即关闭当前 `AccountCall`，并在关锁时关闭本地存储。已经提交的服务事务不能被客户端取消追溯撤回。

## 结果与宿主动作

| 结果 | 含义 / 后续动作 |
|---|---|
| UP_TO_DATE | 追上本轮已观察版本；不保证未来没有其他设备写入 |
| PROGRESS | 旧请求已确认，但本地后续编辑或已观察新版本仍需再协调 |
| DISABLED | 同步关闭，本轮零网络请求 |
| RESET_REQUIRED | 暂停自动工作，等待重新认证与显式确认流程 |
| WAITING_UNDO | 当前本地撤销窗口未结束；期限后再调度 |
| NEEDS_RESOLUTION | 两侧和选择已持久化，等待完整选择及明确确认；原生 UI 已接入 |
| RETRY | 本地修订或服务版本竞争；宿主采用有界退避再调度 |

网络失败、身份过期、磁盘/密文损坏等异常不伪装为成功。网络适配器仅把已知写入拒绝映射为 revision、授权、重置三类；幂等键不一致等错误原样保留，不能当作普通 CAS 重新加密绕过。账号 scope、响应大小与回执身份校验仍由生产客户端执行。自定义执行器抛异常时，适配器也负责关闭其创建的 call。

## 验证范围

- `SyncRunnerTest`：9 条受控边界测试，覆盖首次授权、快进与无重复上传、未知结果重开、CAS 重合并、字段/重复冲突暂停、本地编辑竞争、关闭/账号隔离/晚到结果、真实 10 秒规则下的撤销投影、会话授权与重置。受控 remote 不算服务 E2E。
- `AccountSyncRemoteTest`：2 条 HTTP 边界测试，覆盖逐次获取访问凭据、身份校验、错误分类与取消关闭；回应夹具不算业务服务。
- `SyncRunnerIntegrationTest`：生产执行器与 HTTP 客户端、真实 CIO/SQLite/SMTP、两份不同设备钥的加密文件以及恢复钥解开的第二根钥。注入第一次真实提交后的回执丢失，重开自动重试；两端并发写产生真实 CAS 拒绝，执行器自动重新合并，传播正式删除，最后清云使两端暂停。调度由测试调用每轮入口，不手工代替执行器编排 stage/ack；不是 Android UI 或两台 Android E2E。
- `SyncRunnerDeviceTest`：实际 Android ART、两份隔离加密文件、共享生产执行器与真实宿主服务。覆盖文件重开后精确队列重试、第二登录会话恢复/写入、收敛、保存 BOTH 后重开并明确确认、关闭后零新请求。只有一台模拟器，重开文件仍在同一 instrumentation 进程，不声称 Keystore/跨进程/双设备/UI 调度已验。

```powershell
. ./scripts/dev.ps1
./gradlew.bat -PcoreOnly check jacocoTestReport
./gradlew.bat :app:assembleDebug :app:assembleDebugAndroidTest :app:lintDebug :server:deviceHarnessClasspath
./gradlew.bat --stop
python scripts/android-account-http-tests.py --serial emulator-5554 --runner --output evidence/local/android-sync-runner
```

具体执行状态、报告与 APK 哈希见 `docs/progress.md` 和阶段证据。CI 已配置该命令，不代表远端已运行。冲突草稿与选择已经持久化；账号偏好、存储绑定、串行 refresh 和进程内取消/重试已由 [Android 自动同步](android-auto-sync.md)接通；原生冲突页面和云端副本管理也已接入。API30 双 Android 恢复已有限定证据，仍需进程终止恢复、系统锁组合、高版本、真机和完整双设备矩阵。
