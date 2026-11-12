# 删除在途与应用锁边界

T05限定设备矩阵，证据在`evidence/delete-inflight-lock-2026-11-12/`。生产main与APK保持`5b2181…`，新增测试/独立文件锁进程、元数据门禁和CI接线。不是提交期间强杀、断电、所有原子替换内部时刻或完整T05验收。

## 两个实际位置

**读取事务前锁定（before-lock）。** 正式UI先创建受真实PIN保护的GitHub（SHA256/8位/60秒公开凭据）及Notion存活项。另一个同UID、不同PID的test-APK app_process持有实际`vault-state/state.bin.lock`。正式UI点击删除后，必须观察到同一工作线程中的`SyncJournalStore.updateLocal → EncryptedFileStore.withFileLock → FileChannelImpl.lock`栈，证明请求已到达真实OS文件锁。

实际Home使应用锁定，关闭现有仓库/明文文档并清空UI；宿主在收到锁定标记后才释放文件锁。等待该次新建的ViewModel协程任务完成，仍必须锁定且无旧错误/数据重新发布，旧仓库不可读。重新PIN解锁后，真实索引密文与原字节完全一致、localRevision仍为2、两个原ID/凭据保持；随后force-stop并用新PID/实际PIN再核对。这个位置在读取和创建新对象之前，不冒充已暂存新对象而未替换索引的中断位置。

**提交完成而UI尚未继续时锁定（after-lock）。** 在一个真实Main runnable中调用已安装删除按钮的实际语义回调；正常IO工作线程执行生产存储事务。Main暂不返回，在观测真实索引密文改变后，通过当前实际LocalVaultRepository重读AEAD数据，要求localRevision从2变3、GitHub已删、原ID对应pendingUndo/墓碑正确，而ViewModel仍保留旧行/无新撤销快照。之后调用实际`MainActivity.lockInterface`，包含原有model.lock与UI代次失效，再让Main返回。

这是受控时序的真实存储/锁定集成，锁定入口通过测试反射调用，不宣称自然Home事件恰好发生在该微小窗口；随后仍有实际Home、PIN与新进程路径。测试没有替换仓库、密钥或时钟，没有向产品加入fault开关或Mock。4秒是整个Main观测区间的通过上界，不是对同步FileChannel读取的硬抢占保证；失败/ANR必须拒绝设备验收。实际成功样本为79ms，不能泛化成性能基准。

锁定后原协程任务必须结束，旧仓库关闭且UI/文档保持锁定。真实时间越过已实际存储的原撤销期限后再PIN返回，Notion及GitHub原墓碑保持，撤销不复活；宿主再force-stop、新PID用真实PIN重读同样结果。仓库重读使用真实生产加解密/格式，并不是独立密码学oracle；只读反射不注入业务状态。

## 当前实际结果

产品SHA-256：`5b21812588446b493529e9d25ae20cd32ba688bcedd4d9e5c3c0787c7ad45333`；最终测试包：`9b04cdacf42b461e1991e2ea920457b3fdac1650c97f783dd5b55a80cd478f44`。

| 范围 | 实际证据 | flow / 含启动清理的总秒数 |
|---|---|---|
| before-lock两阶段 | 原修订2；实际阻塞79844、Home锁定80034、释放观测86361；原密文完全一致；PID2235→2582 | 58.45 / 116.67 |
| after-lock两阶段 | Main75709→75788；实际提交观测75770、真实仓库重读75779、锁定75788；修订2→3且VM仍旧；任务完成观测75815；PID2164→2443 | 56.78 / 112.41 |
| 共享夹具窗口内撤销两阶段回归 | 正常UI撤销原8.411秒内完成；第二次返回原期限自然到期及冷进程保持 | 55.34 / 103.53 |

首轮在ready前因测试反射把实际Long代次字段按Int读取而失败，未触发删除（flow24.52/总72.41秒，测试包3e278a…），原记录/输入/产物保留。改为getLong后编译和设备用例通过。独立审查另指出DI1：旧判定仅限制密文变化轮询3秒，尚不能证明整个Main读取/锁定区间有界；Android端与宿主已共同检查完整`mainStarted → mainFinishedAt ≤4000ms`及先后顺序，8秒反例拒绝，限定复核无确认新增P0–P2。叙述审查没有运行设备或提供安全认证。

90项Python工程测试含5项新元数据反例：错误文件/UID/进程、缺实际锁栈、密文被改变的拒绝路径、未实际提交或UI已新、完整Main超预算、反序和真假类型均拒绝。公共夹具及完整身份断言抽取至原测试基类，同包窗口内UI回归已实际重跑。三次构建成功，CI两种case分别配置并经actionlint检查，未远端执行；App单元测试/完整本地/云/release未在本轮重跑。

四次设备运行（含首轮失败）的系统健康、临时PIN/锁屏设置、自有AVD/私有ADB清理通过；before-lock文件锁helper实际退出且设备PID消失，用户默认ADB保留，宿主clipboardSharing原true未写注册表。清理通过不把失败业务改成成功。

```powershell
. ./scripts/dev.ps1
./gradlew.bat :app:assembleDebug :app:assembleDebugAndroidTest --no-parallel --max-workers=1
python scripts/android_emulator_tests.py --avd xallor_regression_diag --suite delete-inflight --deletion-case before-lock --gpu host --memory 2048 --cores 4 --reset-test-data --output evidence/local/delete-before-lock
python scripts/android_emulator_tests.py --avd xallor_regression_diag --suite delete-inflight --deletion-case after-lock --gpu host --memory 2048 --cores 4 --reset-test-data --output evidence/local/delete-after-lock
```

本记录本身不验证暂存对象未换索引或提交期间实际杀进程；后续已由[删除强杀专项](android-delete-commit-cut.md)独立补充。断电、同步/扩展等其余锁组合、高版本/真机与完整交付仍未验证；不得用普通冷进程重开替代这些边界。
