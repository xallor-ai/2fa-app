# 删除暂存与提交后的实际强杀

API30限定矩阵，证据在`evidence/delete-commit-cut-2026-11-12/`。产品main与APK保持5b2181…；本轮只有测试、宿主驱动、门禁和文档变化。不是断电/OS重启、全部存储故障、高版本/真机或完整T02/T05验收。

## 实际到达的位置

**before：新对象/临时索引已写，正式索引未换。** 通过实际ViewModel当前仓库，读取其storage→manifest→commitGate对象及索引路径，确认对应当前真实文件。测试Java线程只持有这个已有monitor，没有替换仓库/密钥、注入生产callback或修改业务数据。正常UI点击删除后，真实生产线程完成对象写入、加密临时索引写入及`force(true)`调用，然后在`EncryptedFileStore.replaceAtomically`等待monitor。另一个观测线程必须实际看到BLOCKED状态及该方法/SyncJournalStore.updateLocal栈，旧索引、新对象和唯一临时索引同时存在。

**after：正式索引已换，界面尚未继续。** 在真实Main内调用已安装按钮的语义回调，先只轮询原子索引摘要；待实际仓库同步读取确认修订2→3、删除/pendingUndo/原ID/墓碑正确，ViewModel仍是旧行，才进入单独命名的Main等待方法。观测线程必须取得该真实Main栈、活动等待标识和旧busy UI状态。完整对象清单只在仓库同步之后读取，避免与事务GC/创建竞争。

这些是受控时序的真实存储/进程测试，不宣称自然发生了某个竞争。只有test APK含监视器/反射/等待代码，产品APK没有fault开关，真实加密文件、内核进程、系统PIN和生产读取/正常写入均未由Mock替代。API调用`force(true)`及进程终止测试不构成物理掉电保证。

## 新鲜见证与宿主强杀

宿主每次生成新UUID；先写同目录临时挑战文件，验证真实摘要，再原子改名发布完整值。观测线程只在真实位置取得后发布包含随机值、PID/UID、实际栈、活动标识、期限及文件指纹的见证。before等待上界30秒，after为12秒；宿主拒绝过期、旧PID/旧挑战和不符的文件/栈。

宿主shell UID2000用一次脚本检查目标PID和设备时间，随后`am force-stop com.xallor.app.debug`，检查PID消失和终止后的时间。`/proc/uptime`只有10ms精度，前后新鲜度均按保守上界计算，特别要求`after + 10 < holdDeadline`，避免向下取整误接受超时窗口。见证必须足够新，期限未被延长；慢到错过窗口则失败，不重试业务制造通过。

被杀的instrumentation必须不是OK，并确实报告Process crashed/INSTRUMENTATION_FAILED。它单列为预期中断，不算正常成功测试。

## 强杀后和新进程

强杀后先由宿主核对整个限定journal目录的文件名、字节长度和SHA-256以及包装密钥文件摘要，必须与见证完全一致；不是仅比较一个状态标签。新PID的`@BeforeClass`在Activity/ViewModel创建前再次核对相同指纹，禁止通过重置或修复文件来制造恢复。

随后使用真实系统PIN和生产仓库读取：before必须仍有两个原ID、原公开密钥及非默认参数、原修订且无删除；after在原撤销期限自然经过后，只保留Notion和GitHub原墓碑/operation。再通过正常UI添加第三个公开令牌，核对旧数据/删除结果仍保持，证明正常写入可继续。before还实际检查未提交的新对象和临时索引已由正常事务GC安全清除；测试不手动删除这些文件。after的`stagedOrphansRemoved=false`仅表示没有启用这项未提交孤立对象断言，不表示实际清理失败。

指纹及业务读取使用真实生产格式；没有提取原始设备数据密钥/包装密钥或注入模型数据，但不冒充独立密码学解密oracle，也不证明整个堆/磁盘介质可被安全擦除。

## 当前结果与原记录

产品SHA-256：`5b21812588446b493529e9d25ae20cd32ba688bcedd4d9e5c3c0787c7ad45333`；最终测试包：`2f255b4d5d952e5078a9d7e6411d3902645acb03bc36113ced0e948d694874d0`。

| 场景 | 实际观察 | 正常/预期中断 | flow / 总秒数 |
|---|---|---|---|
| corrected-before | 7个文件，1新对象+1临时索引；monitor持有62242、见证62423、强杀62710→62880；PID2186→2431；恢复及正常UI GC通过 | 1 / 1 | 37.20 / 85.31 |
| corrected-after | 6个文件，无临时索引；实际提交63281、Main等待63282、见证63307、强杀63540→63710；修订2→3；PID2170→2484；恢复/正常写入通过 | 1 / 1 | 44.75 / 94.42 |

时间单位为设备毫秒，宿主值按厘秒取整并执行上述裕量检查。两项正常恢复与两次实际中断分别记账；不能说四个正常业务测试通过。系统健康、PIN/锁屏、自有instrumentation/AVD/私有ADB清理通过；用户默认ADB保留，宿主clipboardSharing保持原true未写。

首轮first-before失败（测试a54430…，flow31.83/总87.38秒）：最终挑战文件创建即被Native看到，内容尚空，严格UUID检查失败；未取得边界见证、未执行强杀。改为摘要确认后的原子发布，两项纯宿主反例保护“先校验再发布”和坏摘要不发布，原失败/输入/APK保留。静态自查也把进行中全目录轮询改为只读原子索引；原代码并未实际跑到after。

独立审查DC1指出厘秒向下取整可能让超期强杀误通过，shell和宿主共同留足10ms裕量，含13005ms期限/实际13009但显示13000的具体反例。100项工程测试通过；最后补入该精确非对齐反例后重跑100项，设备运行代码未改。独立限定复核无确认新增P0–P2，原/修正报告及读取哈希保留；这是叙述审查，不是安全认证或审查窗口亲自执行设备结果。

三次构建成功；CI两个cut分别配置并经actionlint检查，未远端执行。本轮未重跑App单元测试、完整本地/云/release；原来[在途锁定端点](android-delete-inflight-lock.md)属于其当时的不同测试包，不能说在本轮新包全部重跑。

```powershell
. ./scripts/dev.ps1
./gradlew.bat :app:assembleDebug :app:assembleDebugAndroidTest --no-parallel --max-workers=1
python scripts/android_emulator_tests.py --avd xallor_regression_diag --suite delete-cut --deletion-cut before --gpu host --memory 2048 --cores 4 --reset-test-data --output evidence/local/delete-cut-before
python scripts/android_emulator_tests.py --avd xallor_regression_diag --suite delete-cut --deletion-cut after --gpu host --memory 2048 --cores 4 --reset-test-data --output evidence/local/delete-cut-after
```

不要用这些受控端点或普通进程强杀替代内核原子rename内部各时刻、设备掉电/写满、同步及扩展全部锁组合、高版本/真机和正式release验证。
