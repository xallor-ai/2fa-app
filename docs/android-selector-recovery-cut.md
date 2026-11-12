# 损坏选择记录修复的 Android 中断测试

2026-11-11限定矩阵已通过，结果位于`evidence/selector-recovery-cut-2026-11-11/`。编译、纯数据判定测试和上一轮正常选择记录的中断不替代本场景；本页以本轮实际回执为证据。

## 可读旧库与拒绝回退

测试先通过正式UI创建一个应用锁关闭的旧库，保留其真实可用的Keystore别名和包装。随后写入公开的非ASCII损坏选择记录，CLEAR_TASK重开正式MainActivity。应用必须强制恢复保护、保持空展示，忽略迟到的关闭应用锁回调；不能因为旧包装仍可解密而选择旧库。

新库仍从独立加密公开备份经真实DocumentsUI恢复，分别以两次系统PIN创建、解开新设备包装。测试helper在独立run-as/app_process进程持有原选择锁，观察的生产入口必须是`VaultLocations.activateRepair`或实际编译的`activateRepair$sync`，不接受普通activate或分配入口。提交前验证候选目录的`retained-selection.bin`与原损坏字节完全一致。

沿用两个真实切断边界：选择修复前，以及选择已修复、原主线程回调尚未运行时。20秒、主线程真实起点12秒及切换标记后8秒约束保持；宿主force-stop前后均检查实际截止。每个场景结束目标应用/其instrumentation，然后在新PID、真实PIN下读取候选库；中断不计成功测试。

冷启动前比较两份完整密文集合和别名状态。before必须仍保留损坏值、拒绝选择/拒绝旧内容展示；after必须选择新候选。两种模式还通过实际无认证旧包装解密旧库，证明它确实可读，同时断言正式模型/界面不包含旧令牌，原选择及密文没有被这次只读观察改变。

## 字节传输与范围

选择记录统一按原始字节Base64记录，宿主读取使用设备SHA校验，不将非ASCII替换、换行转换或路径归一化当作修复。legacy基准仍使用严格合法选择解析；damaged只接受独立定义的公开损坏夹具，切换后仍要求合法的新候选ID。

```powershell
. ./scripts/dev.ps1
./gradlew.bat :app:assembleDebug :app:assembleDebugAndroidTest :app:lintDebug --no-parallel --max-workers=1
python scripts/android-recovery-crash-tests.py --avd xallor_regression_diag --selector-state damaged --cut before --gpu host --reset-test-data --output evidence/local/selector-cut-before
python scripts/android-recovery-crash-tests.py --avd xallor_regression_diag --selector-state damaged --cut after --gpu host --reset-test-data --output evidence/local/selector-cut-after
```

仅接受未运行的专用`xallor_`模拟器和明确debug数据重置。测试PIN、锁屏控制、精确公开备份夹具、helper及自有AVD/ADB都必须清理通过。CI扩为legacy/damaged与before/after的四项独立矩阵；本机串行运行。默认legacy基准和无故障标准恢复也需回归。

范围是API30模拟器、独立备份、损坏值修复；不包括选择记录缺失、云账号恢复中断、真实硬件、断电、当前完整release或全T02。产品main代码不因测试增加故障入口。

## 实际结果

- damaged-before 130.47秒、damaged-after 135.08秒；两个真实冷启动各1/1，两个实际Process crashed中断单列，清理用例另计。新PID确认旧包装仍可读取原令牌，但正式模型/界面不回退；损坏字节和retained记录、两份密文保持，after通过真实PIN打开新候选。
- damaged-after实际主线程阻塞2.388秒时完成强杀，仍在原12秒与切换后8秒期限内。保留真实activateRepair$sync/commit/FileChannel堆栈及新旧PID。after公开夹具截图已查看。
- 同一包的legacy-before 156.47秒、legacy-after 124.19秒均通过，after实际阻塞3.254秒；默认基准未因字节格式或模式扩展失效。另标准无故障恢复3项通过（flow83.53秒，总143.17秒）。四项冷启动业务、四项清理、四次预期中断和标准3项分别计数。
- API30 AOSP、非root、四核/host/实际2028176KiB。四项及标准回归的系统健康、PIN/锁屏、精确公开备份夹具和自有helper/AVD/ADB清理全部通过。未操作用户默认ADB；本阶段未修改宿主剪贴板共享设置。
- 产品APK仍`173defd6f95793d189dfbce21898afd4b0e962fe2d1ea6520d187053f41291be`，测试`87ad0f548eedb06a29a984c51fa85a16ebf6e95d0faec5a18c2270f4e060b985`。构建/lint6分54秒通过；65项Python工程测试、CI四项矩阵语法检查通过，远端未执行。独立桌面限定审查未确认新增P0-P2，8项隔离witness检查和具体负向探针通过；没有把它称为完整安全认证或宿主独立解验retained明文。

上轮两次失败、其旧包/源码和传输差异记录保留在独立历史目录，没有覆盖。本轮所有五次设备运行首次通过；仍不据此宣布整个工程目标完成。
