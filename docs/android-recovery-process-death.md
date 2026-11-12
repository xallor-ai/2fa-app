# Android 恢复切换过程中的进程终止

2026-11-11两个切换边界在API30实际通过，分别使用全新专用应用夹具。结果为`evidence/recovery-process-death-2026-11-11/before-attempt3/`及`after-attempt1/`；不把编译、纯数据反例或历史成功恢复后的冷启动当成本场景通过。

## 实际生产路径与测试控制

通过正式Compose页面创建旧保险库、实际删除其AndroidKeyStore别名、从真实DocumentsUI读取公开独立加密备份，并在原生预览确认恢复。新的设备包装由两次真实系统PIN分别创建和解包校验，使用正式`VaultViewModel.replaceVault`与`VaultReplacement.commit`。

测试APK里的`RecoveryFileGate`通过run-as/app_process在另一个Android进程中持有真实`active-vault.lock`。它在新包装创建后、验证PIN输入前取得锁，避免阻塞最初分配候选目录。测试观察提交线程同时位于`VaultReplacement.commit`、`VaultLocations.activate`和`FileChannelImpl.lock`，确认生产代码已经完成包装校验、密文重开、内容核验和文件刷新，正在等待原子选择操作。

- **before：** 保持独立文件锁，宿主结束目标应用及其instrumentation。进程消失后选择记录必须仍为legacy；新进程不能擅自选择可解密的暂存库，应保留旧密文并显示密钥失效/恢复入口。测试再经系统PIN独立解包暂存库，验证数据并未丢失。
- **after：** 提交线程等待锁时，由测试代码短暂阻住原主线程，然后释放独立锁。实际选择记录已切换、新库已提交，但原恢复状态仍busy、完成回调尚未运行。宿主在主线程实际阻塞期限内结束应用；新进程必须经系统PIN打开选中的新库。

主线程起点/截止时间在主线程内部记录；标记生成延迟不延长期限。宿主在force-stop前后核对真实单调时间，并为内核uptime输出的厘秒精度留余量。没有正式应用的故障注入开关；独立helper及主线程控制仅在androidTest APK中。

## 证明与清理

新Activity启动前，测试比较旧库与暂存库的完整文件/摘要集合、选择结果以及真实旧/新Keystore别名状态。新PID再通过系统PIN读取实际密文，检查原令牌ID、分组ID、服务/账号/别名/图标、SHA512/8位/45秒参数和公开夹具密钥、空删除/撤销/同步队列；不能只看列表名称。

被结束的instrumentation必须实际报告Process crashed，不计成功用例。冷进程验证、系统健康、目标进程/helper/自有AVD/ADB退出、测试PIN及锁屏控制还原、精确公开备份夹具删除都必须通过。MediaStore夹具创建后立即原子记录描述，只删除该URI中相符的随机文件名；查询返回null会失败，不能冒充已清理。

```powershell
. ./scripts/dev.ps1
./gradlew.bat :app:assembleDebug :app:assembleDebugAndroidTest :app:lintDebug --no-parallel --max-workers=1
python scripts/android-recovery-crash-tests.py --avd xallor_regression_diag --cut before --gpu host --reset-test-data --output evidence/local/recovery-before-attempt1
python scripts/android-recovery-crash-tests.py --avd xallor_regression_diag --cut after --gpu host --reset-test-data --output evidence/local/recovery-after-attempt1
```

两场景串行执行，不并发构建和AVD。只接受未运行的`xallor_`专用模拟器，重置指定debug包；遇到已有设备凭据时拒绝覆盖。权限为非root shell，helper在debug包UID下运行。

范围是API30模拟器、应用锁开启、独立备份与真实本地恢复；没有后端/云恢复在途、物理密钥失效、断电、更多系统、release或完整生命周期矩阵的通过声明。验收结果必须绑定实际APK、输入和原始回执。

## 构建及首次失败保留

独立审查指出主线程标记晚于实际阻塞起点、MediaStore空查询仍可能报告清理成功两项P2；均已修复，并保留原反例。工程测试63项通过，CI两场景语法检查通过，远端未执行；这些不替代设备结果。

`before-attempt1`实际失败，194.12秒，产品173def…/测试cd871213…：独立文件锁进程与三次系统PIN已完成，原提交栈谓词20秒未命中；没有执行预期强杀或冷启动验收。系统健康、夹具删除、PIN/锁屏控制及自有进程清理均通过。`vault-locations-methods.txt`和`activation-method-analysis.json`核对实际构建产物：Kotlin internal入口编译为`activate$sync`，原精确`activate`谓词不能识别它。修订仅接受这两个确切名称，继续拒绝分配入口或其他模块后缀，并在失败时保留无参数的类/方法观察；并非移除真实FileChannel锁或生产提交栈要求。新结果以随后实际回执为准，原失败及包/输入保持不变。

`before-attempt2`95.80秒失败：已命中实际提交/锁等待，但宿主直接cat文本比较未通过。改用base64原始字节及设备SHA校验，严格ASCII解码后比较，不归一化选择记录。`before-attempt3`现场对照确认shell输出含CR、真实设备文件不含CR且摘要不同；原输出另行保留。没有修补设备上的选择记录，也未放宽before/after截止或业务断言。

## 实际通过范围

- before总147.66秒，强杀前已通过三次系统PIN并阻塞真实提交；原进程结束后仍选择legacy。新PID保持旧库密钥失效/恢复入口，原密文集合未变；再经一次系统PIN解开未选中的暂存库，核对完整夹具数据，未自动切换。
- after总151.53秒，实际主线程110573毫秒开始阻塞，选择切换标记112751毫秒，强杀确认114970毫秒；即主线程阻塞4.397秒、切换标记后2.219秒，仍在实际12秒及标记后8秒期限内。新PID经过两次真实PIN（进入和独立重读）核对选中的新库，旧/暂存密文在Activity启动前均保持。
- 两个正常冷启动用例各1/1；两个实际`Process crashed`中断单列，不计成功测试。两项精确夹具清理用例另计。系统健康、自有AVD/ADB/helper、公开备份删除、PIN及锁屏控制恢复均通过；非root，四核/host图形/实际2028176KiB、应用锁开启。after公开夹具首页截图已查看；before不移除原安全窗口保护作截图。
- 产品APK仍为`173defd6f95793d189dfbce21898afd4b0e962fe2d1ea6520d187053f41291be`，测试为`683be39a632c3d88b496ad2c5d5398e60bf669dcf928c546d2e10280bb01043d`。测试helper只在androidTest APK；当前产品main及APK未改。最后构建/lint4分25秒通过，lint范围以实际报告为准。

同产品/测试包的标准恢复无故障分支另外3项通过（flow87.31秒，总161.89秒），包含实际无安全锁屏前提/设置返回、旧别名失效、错误密码/取消/Home/重建预览、成功切换和另一进程PIN读取；5次流程PIN及1次冷启动PIN，测试PIN/锁屏和全部自有资源清理通过。它没有启用故障控制，不能与两个预期中断混算为全成功测试。

完整T02还不由此验收：本页未覆盖云账号恢复在途、损坏选择记录修复、更多系统/真机、断电和完整release。
