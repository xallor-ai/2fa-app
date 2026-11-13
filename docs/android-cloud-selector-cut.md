# 云恢复：选择记录损坏与丢失的提交中断验证

2026-11-13。补T02的选择记录维度：legacy（选择有效但设备alias已失效）、damaged（公开poison字节）、missing（先实际建立并展示一个旧世代，再删除选择记录）。各覆盖密码/邮箱＋恢复密钥、同步开/关与提交前/后，共24组合。实际API30 AOSP、非root、SwiftShader、系统PIN、Keystore、Compose、CIO/SQLite/Angus loopback SMTP；不是物理密钥失效或真机验证。

## 实现与实际执行

生产APK仍为6c65f9da69078467371d3b6ae9422952407d1e30ed561e77689d902ea0366144，本轮未改生产代码或重建产品。新增CloudSelectionCutFixture只在androidTest中，保留真正可解密的旧根目录/旧世代。初测试编译1分39秒生成291e518…，在损坏注入前的保存按钮显示断言失败（71.5秒/原生10.235秒、0PIN），不计为恢复验证。

共享测试tap改为350毫秒布局稳定期间按需重新滚动，仍保留10秒等待及最终显示/启用断言，业务点击一次。1分23秒构建的新测试包bd7989ca5735bc154981e7b2d970c46ebb094e2905eb7d37bac18b329580e197用于全部成功组合。保存前的可见区域/PID/滚动修正数落盘，host要求与ready同PID且实际显示；不是唯一IME根因证明。

矩阵前14项在matrix目录通过；第15项missing/email/on/before在ready后pm path查询返回1（112.61秒），未启动文件锁helper。旧通用错误未保存查询输出，不知道具体包或唯一原因。随后仅将APK路径查询前移到启动原生测试前，分别记录app/test查询输出与状态；非0、非法/多条路径或超大输出仍硬拒绝，没有重试。日志保存文本有界，完整子进程输出仍先进入内存；启动/超时异常不保证生成该JSON。

后10项使用path-inputs绑定的脚本，在matrix-path与matrix-resumed通过。旧会话在一个后续模拟器boot期间丢失时，该次无receipt、未进入PIN/原生屏障；核对无存活QEMU/java/adb后，仅补余下三项，未把未完成启动计作通过。visibility-inputs、path-inputs及最初inputs分别保留，不称全部24均用最后版本host重跑。产品和成功测试APK始终相同，恢复marker与截止判据未变。

实际24个冷JUnit与24次已验证预期切点中断通过，总外层3271.95秒；不是48个通过JUnit。独立逐项校验脚本audit_matrix.py及24行原始结果见evidence/cloud-selector-cut-2026-11-13/matrix-results.json。原始两次拒绝与未完成boot均保留。

## 核对内容与限制

- 损坏/丢失场景旧alias仍存在、包装未受应用锁保护，冷进程实际解密旧root；missing另解密prior。旧令牌未出现在当前模型/界面，选择无效时拒绝使用旧目录。禁止关锁测试是调用生产setLock(false)，不是点击设置开关。
- before维持poison/缺失选择，after精确选择新candidate；candidate完整文件指纹、retained-selection记录、真实生产FileChannel锁/activateRepair栈及不同PID一起核对。旧密文指纹仅覆盖明确指定路径，不等同整个目录零写入。
- 恢复库的完整初始令牌/组/别名/图标/参数/密钥、组墓碑、同步基线、账号session/bundle/root/密码及恢复包装、方法对应recovery保留、同步偏好和后续上传均验证。使用生产加密API，不是独立密码学实现。
- 禁止同步的静默窗口至少32秒；入口审计区分应用与显式peer检查。after只有明确继续UI操作后才增加云revision；原20秒before边界、12秒主线程冻结及250ms余量均未放宽。

工程脚本最终164项：163通过，1项因主机不允许创建symlink而跳过，verbose日志给出具体名称。新增反例覆盖选择/可读性证明、非布尔标记、路径查询失败落盘、单次查询与非法/超大输出拒绝。静态16模块边界与三workflow actionlint通过，CI扩为24项但远端未运行。未重复App/core/server全量UT或完整release验收。

## 复现

```powershell
. ./scripts/dev.ps1
./gradlew.bat --dependency-verification strict --max-workers=1 --no-parallel :app:assembleDebug :app:assembleDebugAndroidTest :server:deviceHarnessClasspath
python scripts/android-recovery-crash-tests.py --avd xallor_api30_aosp --recovery-source cloud --selector-state missing --cloud-method email-recovery-key --cloud-sync disabled --cut before --gpu swiftshader --reset-test-data --output evidence/local/cloud-missing
```

必须使用允许清除的专用AVD及空输出目录。原始runtime目录包含临时身份和数据库，不进入分享证据ZIP。host GL native crash P2、公网账号/SMTP与TLS、R8网络、高OS/真机、损坏选择与旧锁保护的其他组合、响应晚到/身份切换、断电/写满仍未整体验收。用户暂缓公网验证、没有真机的约束继续遵守，完整目标保持active。

## 同包回归及阶段总计

标准云恢复两项104.286/13.718秒、flow133.75秒/外层190.77秒通过；默认独立备份after控制109.27秒、冷JUnit8.921秒/PID2196→2569通过，真实SAF/系统PIN/完整冷读及文档清理完成。阶段共27个通过JUnit、25个已验证预期切点中断；两次原拒绝与一次未完成boot单独保留。整个应用、核心与后端全量测试没有在本轮重新执行。独立审查为限定只读证据检查，非安全认证或新一轮设备执行。
