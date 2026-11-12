# 平台资料扩展：运行时、加密宿主与 Android 接线

2026-11-02。实现 `extension:profile`、`provider:github` 和 `extension:profile-storage`，已写入 Android hook、保险库存储、备份/同步及显示接线。**API30在线查询与受控资料同步链路已通过，其他设备边界仍待验**；不能用宿主 JVM 测试或受控缓存改名代替真实 GitHub 改名流程。原始产品约定见 `outputs/平台资料更新扩展规划.md`。

## 依赖与调用

`provider:github → extension:profile → Kotlin/coroutines`。两者不依赖 `core:*`、Android 或服务端。`extension:profile-storage → extension:profile + core:sync/vault` 提供宿主；依赖不反向进入核心。Android 自有 `ProfileHooks` 接口按编译开关选用正式或空实现；适配器列表为空也合法。`-PprofileExtensions=false` 不向 APK 引入这三个扩展/适配器模块，但保留核心对加密显示缓存的兼容读写。包检查不等于移除后的设备功能验收。

宿主在自己的 UI/事件循环线程构造 `ProfileRuntime(scope, adapters, host, clock)`，传入解锁/账号/联网策略。只有本地提交成功后调用 `committed(target, scan)`；该调用立即返回，网络在子协程中执行。回到前台只 `refresh(existingTargets)`，不会用历史标签补建关联。删除或修改绑定时调用 `invalidate`；锁定、关闭联网、退出或换身份更新 `session`；销毁时 `close`。运行时和 `ProfileHost` 必须在同一串行事件循环调用，不支持从任意线程并发修改宿主状态。

接口只包含条目 ID/修订、原始服务与账号标签、来源证明及资料绑定；没有密钥、OTP、完整 URI、保险库对象、别名、分组或写库句柄。DTO 的 `toString` 隐藏资料值。该类型边界不替代宿主正确提取脱敏字段。

## 已实现规则

- 首次关联仅接受本次在线、未改标签的标准扫码，窗口默认 5 分钟；手工、Google 批量导入、备份、离线提交及已过期候选不进入首次解析。解析器保留标签前缀与显式 issuer 的来源信息，`PendingImport` 不保留完整 URI；Android 只在标准扫码事务成功且新条目实际存在后通知 hook。
- GitHub 适配器要求原始 issuer 和标签前缀均为 `GitHub`，只接受合法 handle。按名称解析后返回 login 必须大小写不敏感一致；按 ID 刷新必须返回相同 ID，只接受 `User`。名称解析属于 `label_lookup`，不证明二维码新鲜度或账号所有权。
- 已绑定条目默认 24 小时到期后刷新。404 保留旧资料并标记暂停，不改查旧用户名；不同远端 ID 不换绑。未变化的 login 返回 `CHECKED`，仅推进本地查询时间，宿主不得为此反复上传云快照。
- 并发最多 2、单次超时默认 5 秒、最多 3 次尝试；指数退避与服务端 Retry-After 取较长者。首次查询的退避不能延长关联窗口。同身份关闭联网/锁定保留退避；取消任务并拒绝不合作适配器的晚到回复。
- 提交前重读条目与修订、核对会话代次。`ProfileHost.applyIfCurrent` 是可挂起接口，宿主在 IO 调度器上调用真实保险库事务。扩展中的修订是会话内的条目代次，不再直接使用全局保险库修订；无关令牌或同步记录写入不会使候选失效。同一 manifest 锁内重读当前条目，比较宿主私有的带随机会话钥 HMAC、完整资料扩展和绑定。密钥、算法参数、来源标签、别名、分组或图标变化均拒绝旧结果；HMAC/种子不进入扩展 DTO、日志或持久格式。
- 删除/编辑显式使条目代次失效，锁定/退出/策略变化关闭整代写句柄；较旧的 UI 快照不能倒退代次。这个机制是会话内守卫，不是持久的逐条操作历史，也不宣称识别未观察到的任意跨进程改后还原。修复已有“同步期间丢首次补全”的回归和真实 HTTP/SQLite 集成证据；Android 实际交互验收在本文及阶段证据中单独记录。不会在之后按历史名称补建关联。

## 存储、生命周期与显示

- `ProfileMetadata` 复用已有加密 `extensions` 容器，以令牌 ID 为键；字段包含原始 issuer/account，来源不再匹配时回退原标签。未知版本保留而不执行，不被自动查询覆盖。已绑定 provider/host/ID 不允许自动改变。导出 otpauth 仍使用原始标签，密钥和参数完全不变。
- 名称变化与 404 暂停写保险库并进入正常同步；名称未变仅写独立加密 `profile-freshness.bin`。该文件不进入备份或同步，按绑定内容指纹应用 TTL，重开后生效，不能让旧绑定检查时间覆盖新绑定。写检查时间不推进 manifest 修订或唤醒云同步。
- 备份只携带所选活跃令牌的资料，恢复发生 ID 映射时同步映射缓存。删除保留撤销窗口需要的缓存，到期清理；同步与云删除不携带已删除条目的缓存。保留冲突双方时为派生 ID 复制相应资料；已知格式的缓存冲突确定性收敛，不干扰用户别名的独立冲突选择。
- Android 账号策略通过同步回调立即使扩展失效，避免仅观察 StateFlow 时漏掉快速开关。关闭联网、锁定、退出或身份变化关闭独立写句柄；主保险库仍可用。保存前捕获策略代次，保存期间关再开也不恢复旧候选。开启扩展存储失败只影响扩展，不清空或覆盖保险库。
- 首页、详情、云副本、恢复预览按“用户别名 → 有效自动名称 → 原始标签”显示。搜索匹配三者与服务名称。详情/云编辑仅在名称字段被编辑时写入别名；普通保存不会把自动名称固化为别名，后台刷新不重置输入草稿。清空别名恢复自动/原始名称。
- GitHub 只在账号已登录且解密、保险库解锁、同步开启时查询；账号操作期间暂缓。无扩展构建仍读取兼容缓存，但不联网刷新。当前 TTL 在解锁、回前台及保险库重新读取时检查，不运行常驻后台定时抓取。

## 当前可移除构建验证

2026-11-03，在 Gradle 9.3.1 / AGP 9.1.1 / compile SDK 37.0 及后台令牌展示实现下，`-PprofileExtensions=false` 实际构建完成：51/51 App 单测，lint 0 错误、17 警告；APK `63abb494…` 的 20 个 DEX 无扩展/适配器包引用，95 条许可和 10 份正文与该变体运行依赖图完全一致。测试 APK 为 `d228f2ac…`。

API 30 独立非 root 模拟器在飞行模式开启、Wi-Fi/移动数据关闭且无默认网络下，本地 15/15 与 force-stop 后恢复通过。测试后再次核对断网，并恢复原无线电控制；系统健康与自有进程退出通过。应用锁关闭，不覆盖账号后端、系统认证或真实平台改名。完整哈希、JUnit、截图和无线电回执见 `evidence/optional-offline-2026-11-03`。无扩展构建的传递依赖版本与启用版存在差异，按实际图核对许可及运行，不借用启用版的测试结果。

## GitHub 网络边界

固定 `https://api.github.com`，仅生成 `/users/{handle}` 与 `/user/{id}`；无 OAuth、Cookie、任意返回链接、重定向或隐式连接重试。响应最多 64 KiB，包括无 Content-Length 的分块读取；错误响应不读取正文。输入/JSON/类型/ID/login 校验失败不会写资料。网络取消传递给 OkHttp；关闭适配器停止其自有连接和执行器。

403/429 的 Retry-After（秒或 HTTP 日期）和限流 reset 形成适配器共享冷却，所有标签及 ID 查询共用；从响应收到时开始计算，避免慢请求缩短等待期。未知错误只返回类别/退避，不透传上游正文或异常详情。此请求会向 GitHub 发送必要的用户名或 ID，后续应用隐私说明须记录；不发送邮箱密码、种子、验证码或完整 URI。

端点、公开查询无需认证及 ID 稳定性依据 [GitHub 官方 Users API](https://docs.github.com/en/rest/users/users#get-a-user-using-their-id)。本阶段固定请求 API 版本 `2026-03-10`，并用生产适配器进行了公开 octocat 查询；不代表实际改名或所有权验证。

## 验证入口与边界

```powershell
. ./scripts/dev.ps1
./gradlew.bat -PcoreOnly :extension:profile:check :extension:profile:jacocoTestReport :provider:github:check :provider:github:jacocoTestReport
./gradlew.bat -PcoreOnly :extension:profile-storage:check :extension:profile-storage:jacocoTestReport
./gradlew.bat :app:assembleDebug
python scripts/audit-profile-artifact.py --mode enabled app/build/outputs/apk/debug/app-debug.apk
./gradlew.bat -PprofileExtensions=false :app:assembleDebug
python scripts/audit-profile-artifact.py --mode disabled app/build/outputs/apk/debug/app-debug.apk
# 显式访问公开 GitHub；不纳入默认确定性 UT/CI：
./gradlew.bat -PcoreOnly :provider:github:probeGitHubPublic
# 真实 Android + 公开 GitHub + 本地 CIO/SQLite（显式访问公网，独立测试 AVD）：
./gradlew.bat :app:assembleDebug :app:assembleDebugAndroidTest :server:deviceHarnessClasspath
./gradlew.bat --stop
python scripts/android-profile-tests.py --avd xallor_api35 --reset-test-data --output evidence/local/profile-new-attempt
```

运行时 UT 使用受控适配器与宿主，覆盖来源、过期、取消、身份/修订、并发、重试和补丁权限；适配器 UT 使用受控响应及 OkHttp interceptor 验证边界，不把它称为真实 GitHub 故障测试。独立网络命令通过实际生产 HTTP 客户端查询 octocat→583231→octocat。没有修改任何远端账号。

宿主测试使用真实加密文件、备份及同步合并，网络资料用受控适配器注入，以验证失效/取消/竞态。`ProfileSyncIntegrationTest` 另外使用实际 CIO/SQLite、HTTP 客户端及两份独立加密日志，验证初次同步期间补全、另一份日志接收缓存、无变化检查不上传、无关远端修改不阻止补全和别名保留；资料响应仍为夹具，不称为真实 GitHub E2E。

`ProfileFlowTest` 是显式设备探测：实际 Compose 登录、合成公开 QR 经生产像素解码后在相机 analyzer 回调边界注入、生产适配器查询公开 octocat、自动加密同步。远端缓存改名由 HTTP 对端受控写入，用于断言草稿/别名/搜索/原始 URI；不是修改真实 GitHub 账号。脚本要求非 root、安装前与测试后无 ANR/crash，保留失败日志并结束自己启动的进程。新增脚本或编译通过本身不代表设备通过。

后续仍须完成更多设备/焦点、锁定/退出晚到结果、无扩展版本的其他系统/应用锁及账号联网组合。真实相机、真实账号改名、404 后同名占用及双 Android 资料同步也未实测。构建与测试的实际证据以阶段记录为准。


## API30在线链路（2026-11-03）

`evidence/profile-device-2026-11-03/private-flow` 1/1通过（instrumentation48.918s/flow61.03s/AVD126.17s）：正式APK687efd2768...、真实Compose登录、公开合成QR像素解码、生产GitHub API查询octocat的ID583231、加密自动上传；正式HTTP对端受控改资料后，编辑草稿保留，搜索仍能匹配被别名隐藏的自动名称，清空别名恢复自动名，原始otpauth URI不变。应用锁关闭，仅一台Android与HTTP对端；没有实际修改GitHub账号，没有物理相机扫码或双Android资料同步验收。

初次API30脚本访问外部Android/data目录遭拒，instrumentation未开始。测试夹具和结果改走应用私有files并核对双端SHA256；业务断言保持，未改正式APK。当前无ANR/crash，UID2000，后端/reverse/自有ADB/AVD清理通过。结果截图已查看，旧API35失败和此次传输失败保留；不要将更换设备后通过称为旧系统ANR根因已修复。


## 无扩展完整离线回归（2026-11-03）

移除扩展构建的APK经实际DEX核对，无ProfileRuntime/ProfileCoordinator/GitHubProfileAdapter及其包引用；42项App UT和lint通过。API30无线电关闭/无默认网络状态下，原完整local套件15/15与force-stop冷启动恢复通过，结束后仍离线并恢复原网络控制。两次网络检查点不是连续抓包；应用锁关闭，物理相机/系统认证/后端账号流程不在此次离线套件范围。默认扩展在线1/1与无扩展离线15/15使用不同APK及依赖图，精确证据见evidence/profile-device-2026-11-03。

实际构建暴露了许可清单只覆盖开启扩展图的问题，新增5个既有无扩展依赖版本的已核对许可，保留原114个条目/所有资产条目不变。维护脚本支持双库存并拒绝同坐标不同哈希，CI已增加无扩展真实离线回归与实际APK许可检查，远端未运行。这些是模块可移除性的工程验证，不表示所有平台资料边界验收完成。


## 2026-11-12限定补充

真实响应后写回等待时Home锁定、旧句柄/任务失效、真实PIN返回与新扫码/加密同步、新PID读取已通过。修复主线程回收真实TLS连接异常；无扩展显式依赖协程后，实际DEX及完整离线回归通过。精确候选、反例与未覆盖组合见[资料锁定专项](android-profile-lock.md)。本文此前的“锁组合未验”仅代表当时候选；不扩展本次限定结果为所有锁/退出组合。
