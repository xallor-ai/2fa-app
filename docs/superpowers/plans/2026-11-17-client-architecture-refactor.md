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

- [ ] typed导航状态独立于Activity系统认证与结果launcher，保留锁定时UI代次失效。
- [ ] AccountController前台账号操作与AutoSyncScheduler分离；统一拥有者、可取消call、单飞refresh和错误策略。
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
