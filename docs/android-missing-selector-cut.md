# 选择记录缺失后的 Android 修复中断

限定矩阵已实际通过，证据位于`evidence/missing-selector-cut-2026-11-11/`；编译、判定器反例或损坏值专项不替代本场景的设备结果。

## 建立过的选择记录与新安装不同

夹具先经正式UI建立一个真实、无应用锁的legacy库。再用生产`VaultReplacement.prepare/commit`及真实Keystore包装接口建立并选择一份不同的代际库；这是测试数据准备，不冒充用户的UI恢复验收。正式MainActivity重新打开并显示`prior-selected`，确认它实际可用后，才删除选择记录。

此时legacy与先前代际仍可解密，且代际目录实际存在。正式应用必须强制恢复保护、保持空展示，不得将丢失的记录当作从未初始化，也不能猜测回退到任何已有库。迟到的关闭锁回调不能降低该策略。

后续经真实DocumentsUI与独立加密备份恢复，新包装创建/校验分别需要真实系统PIN。独立测试包进程持有生产FileChannel锁，精确观察activateRepair/commit挂点；before在发布选择前结束应用，after在选择已发布、原UI回调仍阻塞时结束应用。原20秒、实际主线程12秒和切换标记后8秒约束保持。

## 缺失、空文件与读取失败

标记明确记录`Exists`和原始Base64字节：缺失为false+空载荷，空文件为true+空载荷。设备只有NoSuchFileException归类缺失，类型/权限/其他异常失败；宿主先成功列出私有父目录，观察目录项是否存在，存在时才读取原始字节并验证设备SHA，命令失败不能当作缺失。

before冷启动必须仍缺少选择记录、拒绝选择/展示；after必须选择新候选。候选的retained记录必须为缺失前缀0，不能冒充损坏值的前缀1。新进程先比较legacy、先前代际和新候选的密文，再经真实PIN读取新候选，并独立用真实无认证包装读取两份历史库。后者证明数据确实可用，但正式模型/界面和选择记录没有回退。

```powershell
. ./scripts/dev.ps1
./gradlew.bat :app:assembleDebug :app:assembleDebugAndroidTest :app:lintDebug --no-parallel --max-workers=1
python scripts/android-recovery-crash-tests.py --avd xallor_regression_diag --selector-state missing --cut before --gpu host --reset-test-data --output evidence/local/missing-cut-before
python scripts/android-recovery-crash-tests.py --avd xallor_regression_diag --selector-state missing --cut after --gpu host --reset-test-data --output evidence/local/missing-cut-after
```

CI配置为legacy/damaged/missing×before/after六项矩阵，本机串行验证并回归默认/损坏值及标准恢复。独立helper及故障控制只在androidTest中；精确夹具删除、PIN/锁屏控制和自有AVD/ADB/helper退出都是通过条件。

范围为API30模拟器、独立备份与存在目录下的选择缺失；不是云账号恢复在途、真机/高版本、断电、完整release或全T02验收。

## 实际结果

- missing-before 269.72秒、missing-after 246.16秒均通过。新PID同时解出仍可用的legacy和先前代际数据，正式模型/UI不回退；before记录仍缺失，after选择新候选，三份密文、retained前缀0及真实PIN读取正确。after在测试控制的主线程阻塞7.000秒时完成强杀，保留原实际12秒/标记后8秒硬截止；这不是产品性能数据。
- 同包damaged-before/after158.48/166.77秒，legacy-before/after150.02/132.27秒通过；after主线程分别阻塞3.451/1.894秒。标准恢复3项另通过（flow65.25秒，总102.86秒）。七次设备运行首次通过，六个冷启动、六个清理、六次实际中断和标准3项分别记账。
- API30 AOSP、非root、四核/host/实际2028176KiB。健康、公开夹具、PIN/锁屏、helper及自有AVD/ADB清理全部通过；未操作用户默认ADB，未改宿主剪贴板共享。missing-after公开夹具截图已查看。
- 产品APK仍`173defd6f95793d189dfbce21898afd4b0e962fe2d1ea6520d187053f41291be`，测试`ab5aa5835779da052edbba706bc90da6dd3dac33bb46473fde789c8ca5afd702`。构建/lint6分11秒通过，66项Python工程测试及CI六项矩阵语法通过，远端未执行。独立桌面审查未确认新增P0-P2，9项隔离witness及假传输负向检查通过；没有冒充设备执行或全仓安全认证。

源码、输入、包及实际证据按本轮冻结。先前失败/通过档案保持不变，本轮不继承完整release、外部资源或整体目标通过。
