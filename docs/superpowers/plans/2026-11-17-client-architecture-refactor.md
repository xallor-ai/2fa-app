# 多端客户端架构整改实施计划

基线91d9f07；用户已批准2026-11-17评审建议并要求实施。保留E2EE、现有密文格式、稳定令牌ID、未知回执幂等队列和取消/提交门禁，不引入服务器明文OTP服务。不以重构编译通过代替功能验收。

## 第一阶段：实际缺陷与所有权边界

- [x] F1/F6：verify.yml的R8任务显式生成thirdPartyInventory；profile-live固定Python依赖。增加workflow前置关系负向测试、actionlint。
- [x] F4：SecretBytes借用仅在短锁内复制，回调在锁外执行。线程屏障测试覆盖close、拒绝新借用、并发隔离副本和异常清零；core/model/vault/sync及App构建回归通过。
- [x] F7：EncryptedFileStore使用有界单锁条带，避免嵌套存储操作反向锁顺序死锁；保留OS文件锁和提交gate，真实路径并发回归通过。
- [x] F2：迁移UI从Activity抽出TransferSheet，二维码编码与Bitmap平台渲染分离，在后台生成并处理容量失败，保留URI复制；architecture suite覆盖长合法标签、容量回退和完整URI剪贴板。
- [x] F3：抽取代次化同步暂停资源，失败/取消/读取错误都释放当前hold，旧任务不能释放新hold；sync/logout故障注入和后续本地协调回归已加入。
- [x] F8：缺失的详情/分组目标显式返回；删除无用importSkipped/SettingRow参数和过期readyDeletions辅助，保留完整batch SyncProjection与撤销测试。

## 第二阶段：Android职责与工具整合

- [x] typed导航状态独立于Activity系统认证与结果launcher，保留锁定时UI代次失效；AppRoute契约/回退测试与App debug/release构建通过。AccountController/Import/Backup等生命周期拆分仍后续。
- [ ] AccountController前台账号操作与AutoSyncScheduler分离；第一步已抽出纯策略调度器（退避/wake/结果间隔）并有单测，controller仍暂时持有IO编排；完整分离和账号HTTP回归仍后续。
- [ ] VaultViewModel抽取Import与BackupRecovery协调器，仍由一个解锁会话持有密钥/文档，禁止跨协调器泄漏借用句柄。
- [ ] 普通模块OwnedEmulator/Device/BackendFixture供多端设备场景调用；迁移并发/双AVD/中断测试的不同收尾实现，保留文本/二进制传输和hash检查。

## 第三阶段：多端协议与客户端SDK

- [x] 第一小步：增加只读 `CloudVaultReader` JVM参考实现和 `client-sdk-contract.md`，证明网页/桌面客户端可以在本地解密整库快照并计算OTP，同时没有authorize/PUT/clear能力；互操作、浏览器和其他平台仍未实现。

- [x] 固定当前wire的JS数值范围：SyncVersion epoch/revision限制为9007199254740991安全整数，并加入协议负例测试；超过范围需未来版本化十进制字符串，不静默改变v1格式。完整跨语言schema/向量扩展仍后续。
- [ ] 常规加密云读取从恢复预览流程分离；SDK暴露authenticate/unlock/list/observeCode/sync/lock能力，各平台UI独立。
- [ ] Crypto/Storage/SessionStore/KeyProtection/Transport/Clock平台端口由实际Android与独立Web客户端消费，避免只有接口没有实现。
- [ ] Web验证客户端真实连接后端：登录≠解密、正确材料解密、本地OTP/周期、手机离线、锁定与取消、刷新竞争、清云冲突；受信任整库客户端与第三方单卡隔离分别建模。
- [ ] API文档明确浏览器同源接入、受限session权限、根钥持有范围；单卡投影及可信设备授权不冒充已实现能力。

## 验证与交付

先红后绿；独立任务可并行修改，Gradle/模拟器串行由主线程执行；每阶段审查diff和真实回归，保留失败及其产物绑定。JVM模型/协议/存储、App debug/release UT、实际Android QR/锁/备份/账号同步各自记账。高OS/真机/公网/远端CI仍受原环境约束，重构不自动关闭它们。

本计划是执行跟踪表，未勾选不代表已完成。保持现有工作树为唯一实施版本，不在落后63提交的主目录重复改动。

## 完整治理范围与责任边界

这份计划是当前 Goal 的唯一治理清单。普通功能需求、视觉调整或新平台请求必须先判断是否属于下列范围；不能通过新增临时代码绕过治理门禁。

| 治理域 | 必须治理的内容 | 完成证据 |
|---|---|---|
| 模块与依赖 | module graph、离线/网络边界、平台依赖、版本锁、第三方来源与许可 | `check-repository.py`、dependency verification、thirdPartyInventory、license/package notice报告 |
| 密钥与数据 | SecretBytes、临时副本、借用/关闭竞态、原子替换、跨进程文件锁、旧库迁移、备份与撤销 | 线程屏障、故障注入、JVM集成、Android真实锁/备份/损坏输入证据 |
| Android宿主 | typed navigation、Activity生命周期、认证/相机/SAF、ViewModel职责、同步单飞/取消、UI状态缺失 | App UT、instrumentation、API30真实系统、失败路径和冷进程证据 |
| 账号与同步 | 会话刷新、邮箱/密码解密隔离、E2EE、CAS、幂等、冲突、清云、未知回执和权限范围 | server fresh tests、AccountClient/Sync tests、R8 full matrix、独立解密 oracle |
| 多端SDK | wire schema、E2EE vectors、Transport/Crypto/Storage/Session/KeyProtection/Clock ports、只读 reader、OTP本地计算、JS数值策略 | 跨实现向量、reader tests、各平台实际构建/运行；未实现平台必须标明未验收 |
| 浏览器卡片 | 同源/跨域策略、XSS/CSRF边界、整库与单卡信任模型、只读 capability、锁定/撤销/离线行为 | 实际Web客户端与服务部署测试；不能用“隐藏编辑按钮”替代权限证明 |
| 测试工具 | 进程树、PID/出生时间、宿主观察、ADB/reverse、文本/二进制传输、失败保留、脱敏 | Python UT、actionlint、真实设备 receipt；未知进程不得按名称终止 |
| CI与交付 | 每个脚本调用者显式依赖、clean checkout产物顺序、远端运行状态、APK/server/source/evidence manifest | workflow prerequisite tests、actionlint、远端 job receipt、逐文件 SHA-256 manifest |
| 运维与发布 | 本地备份/恢复、WAL、迁移、保留策略、调度/告警、TLS/SMTP、签名、商店与法律 | 运维演练及目标环境证据；未授权项目明确保持未执行 |

## 统一完成门禁

每个治理条目必须同时具备：实现或明确拒绝边界、一个可重复的测试/检查入口、与源码和工件绑定的原始证据、失败记录、文档状态和维护责任。以下任一情况都不能标记该条目完成：只编译、只做 mock、只读历史报告、只跑静态 YAML、只在单一环境成功、失败被新结果覆盖、依赖工作机 ambient 状态、或把外部条件缺失写成产品行为。

每次提交前自动执行：

```text
git diff --check
python -m unittest discover -s scripts/tests -p 'test_*.py'
python scripts/check-repository.py --output <outside-evidence>/repository.json
python scripts/check-workflows.py --output <outside-evidence>/workflow-lint
./gradlew.bat --dependency-verification strict --no-daemon --no-parallel --max-workers=1 <relevant tests>
```

每次交付前必须更新：当前状态、验收矩阵、失败范围、manifest、源代码归档和未验证清单。交付 manifest 必须声明 `wholeGoalComplete`；临时测试签名、fixture origin、缺少真机/远端/公网授权都必须在 README 和审计中明确写出。

## 外部条件处理规则

真机、高版本健康模拟器、公网SMTP/域名/TLS、目标部署主机、远端CI账号、正式签名和商店账号属于外部输入。没有这些输入时，继续完成可本地治理、测试和交付整理；连续三次相同外部失败后保留原始证据并将条目标为 blocked/未验收，不通过重复运行或放宽断言制造进展。外部输入恢复后，从对应条目的原始失败边界继续，不重用不匹配候选的绿色结果。

## 最终退出标准

治理 Goal 只有在以下条件全部满足时才可结束：计划各条目有明确 `done`、`deferred` 或 `blocked` 状态；done 条目有当前源码/工件/测试证据；deferred 条目有用户或产品范围依据；blocked 条目有连续失败证据和恢复条件；当前交付包和审计链接到同一提交；没有未解释的工作树改动；文档不再把历史候选误标为当前；并且没有将未实现的 Web、macOS、鸿蒙、小程序、真机或公网能力包装成已完成。
