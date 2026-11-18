# 现有实现治理续审（2026-11-17）

范围为现有Android/JVM/服务端/测试工具与文档治理；保留E2EE。Web、macOS、鸿蒙、小程序、新平台SDK、受限第三方session和单卡投影按用户决定延后，不计作本轮待实现产品功能。本文件保留11-17冻结结果，11-18的工具闭合见[最终资源审查](2026-11-18-resource-governance-closure.md)；执行清单为 `docs/superpowers/plans/2026-11-17-client-architecture-refactor.md`。

## 本轮确认并修复

| 问题 | 实现 | 反例与验证 |
|---|---|---|
| 空云快照关闭后仍可复制，reader关闭与最终发布无共同门禁 | aa0d826：snapshot复制/关闭串行且幂等；reader发布与close共用lifecycle门禁，中断前置拒绝，已发布副本与调用方密钥各自独立持有 | 空快照关闭、线程中断负例在旧实现失败；真实HTTP final-head暂停验证在途取消；发布后副本、head变化负例。精确HTTP返回后/发布前窗口由锁序审查支持，不宣称由暂停测试确定复现 |
| JS安全整数上限仍能构造必然无法递增的变更/队列 | 822f1cf：write/revision、clear/epoch保留可表达的后继；authorize采用同一epoch范围；加密准备和持久队列入口提前拒绝 | protocol上限操作负例、sync加密与queue负例在旧实现分别失败；正常边界round-trip保持。localRevision仍是仅本地Long，不混同wire版本 |
| 256条锁让不同文件碰撞等待，且计划误称已消除嵌套死锁 | 68247fe：PathLockRegistry按活跃路径维护锁，持有者和等待者都计数，先解锁再释放lease，归零移除，保留OS文件锁和commit gate | 真实文件旧碰撞路径独立读用例旧实现超时；既有400写竞争、关闭实例/历史路径churn保留；registry顺序16384路径、异常回收、归一化重入与多线程互斥。实际A→B/B→A反向逻辑锁顺序仍由调用者保证 |

源码目录固定为工作树 `r8-account-network/2fa-app`；没有在落后主目录重复修改。

## 独立窗口验证

独立agent只读审查了aa0d826、822f1cf、68247fe，随后独占Gradle强制 `--rerun-tasks` 执行vault/account-client/protocol三个模块；22任务全部执行，退出0，XML实际67项（35/21/11），失败/错误/跳过均0。证据为 `evidence/local/governance-2026-11-17/independent-review/` 的日志、退出码、复制XML、摘要与source-binding；未运行Android或公网。

验证过程发现主线程新增的final-head/published两个表达式体测试推断为非Unit，第一轮并未被JUnit执行。已显式限定Unit，独立窗口核对这两个case实际进入新XML；发现门禁131类/226注解方法/0非法签名仅证明形状，不计为226项执行。原失败和不充分测试日志保留，不把早期162项报告算作包含这两项的结果。

工程Python全量264项：263通过、1权限跳过；仓库静态边界及三份workflow/actionlint检查通过，均为本机执行。工作流校验不意味着远端job运行。

## 继续治理

896de5b已拆出Import与Backup材料协调器：前者持暂存扫描会话、无种子预览和独立提交输入，后者持导出/恢复文件及解密预览；主保险库仍由解锁宿主持有。launchOwned补齐scope已取消/排队启动前取消的资源释放，并保证正在使用材料的worker退出前不提前清理；导出worker内捕获返回字节，取消时不丢失清理句柄。5项Import、3项Backup、3项OwnedWork已实际执行；App双变体各92项全通过，Debug及androidTest构建成功（4m57s、150任务29执行）。4核心模块XML164项全通过，部分任务up-to-date，JVM发现316注解方法无非法签名不作为316项执行。

独立窗口已静态复核接线，未见新增明确P0–P2。PathLockRegistry测试又加owner与三个waiter全部登记后才释放的观测，关闭早前仅压力互斥的证据缺口。完整R8构建成功只属于更早导入切片，不冒充896de5b的release APK已构建/设备验收。

独立窗口随后严格串行执行896de5b候选三轮API30（均exit0/receipt passed）：local18项/0失败/199.62秒，architecture3项/0失败/85.91秒，key-recovery3项/0失败/197.19秒。三轮系统健康、进程树、宿主前后和私有ADB清理均通过，保留原默认ADB。key-recovery还核对真实SAF错误密码/Home预览清除/取消认证/新Keystore保护、不同PID系统PIN恢复、测试PIN移除及锁屏控制恢复；不包含云账号恢复、物理失效、断电、真机或高OS。原始flow/receipt与APK摘要在 `independent-android-*-01/`，独立摘要为 `independent-android-review-receipts.json`；产品ec2d7a90、测试3c097a96，与11-16包分账。

后续已完成：3f34b5b拆分完整后台同步IO/生命周期与前台账号操作；9901419完成公共测试生命周期、普通harness和实际调用者接线，独立UT与AVD结果见[11-18闭合审查](2026-11-18-resource-governance-closure.md)。高版本健康模拟器、真机/生物识别、公网SMTP、远端CI和发布条件保持原未验收边界；不能通过当前本机UT关闭它们。
