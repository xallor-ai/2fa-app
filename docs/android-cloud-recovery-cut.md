# 云账号恢复切换的 Android 中断测试

后续补充（2026-11-13）：当前Debug的两种身份方式与开/关×before/after八项、同包标准专项及默认备份控制见[身份方式与提交中断](android-cloud-email-cut.md)。本文下方保留原密码专项及其旧候选边界，不以新结果改写历史证据。

限定矩阵已通过，证据位于`evidence/cloud-recovery-cut-2026-11-11/`；源码编译、工程反例或已有独立备份中断结果不替代本轮实际云路径结果。

## 真实云与原子切换

使用已安装debug应用、实际系统PIN/AndroidKeyStore、本机CIO/SQLite及SMTP测试身份。独立客户端用生产密码派生和加密接口写入公开云夹具；正式UI读取云端预览、设置“恢复后账号同步”开/关，再由生产CloudRecoveryController/VaultReplacement准备并切换。旧库真实别名失效，旧密文保留。

沿用独立测试包进程持有FileChannel锁、生产commit/activate调用栈、真实主线程冻结起点和原20/12/8秒约束。before结束应用后应仍选择旧失效库，不能激活暂存账号；after在新选择发布但UI回调未运行时结束应用。新进程先在Activity前核对候选全部文件、account.bin、旧数据、选择及别名，再通过真实PIN读取。

新设备密钥必须同时解开令牌、完整同步基线和本地账号材料。检查会话/密钥包/root的身份一致、密码包装与保存root都能通过公开API解开同一实际服务端快照，已保存session也实际被服务接受。初始令牌ID、服务/账号/别名/分组/图标、SHA512/8位/45秒、密钥、deletedGroups及无待上传/冲突/重置状态均检查。

关闭的journal不允许读lease。只为检查基线，测试把实际vault-state密文复制到私有cache，逐文件摘要一致后仅启用副本取得readBase；真实目录/账号前后摘要相等，临时副本在finally清除。不为测试扩大生产密钥接口，也不把启用副本当作产品同步。

## 同步偏好与继续上传

应用网络经测试proxy，显式只读检查走服务直连端口，两者可区分。proxy在请求handler入口记录序号，响应结果另计；未完成或失败请求不能冒充零请求。before未选中和同步关闭的冷恢复观察至少32秒，期间不得出现任何新的应用同步入口，SQLite的版本/密文保持。after同步开启可读head/授权，但在界面指令前不能写快照。

after关闭模式通过正式设置明确开启，随后两种after都经UI新增令牌并由独立密码客户端解密实际服务端快照确认；版本只增加一次。before不激活候选，云版本不变。账号和基线不能靠Mock、仅有标签列表或编译结果替代上述读取。

```powershell
. ./scripts/dev.ps1
./gradlew.bat :app:assembleDebug :app:assembleDebugAndroidTest :app:lintDebug :server:deviceHarnessClasspath --no-parallel --max-workers=1
python scripts/android-recovery-crash-tests.py --avd xallor_regression_diag --recovery-source cloud --cloud-sync disabled --cut before --gpu host --reset-test-data --output evidence/local/cloud-cut-before-off
python scripts/android-recovery-crash-tests.py --avd xallor_regression_diag --recovery-source cloud --cloud-sync enabled --cut after --gpu host --reset-test-data --output evidence/local/cloud-cut-after-on
```

CI配置开/关×before/after四项独立矩阵，实际本机串行。临时后端/ADB/AVD/helper和PIN/锁屏均须清理；cloud没有MediaStore夹具，不伪造SAF清理用例。`runtime-test`内临时数据库/身份材料不纳入分享或CI上传。默认备份控制及标准云恢复也要按真实报告记录回归。

范围是API30、密码云恢复、有效旧选择记录下的密钥失效；不包括云恢复中的损坏/缺失选择、邮箱/恢复密钥在途组合、真机、高版本、断电、完整release或全T02/整体目标验收。

## 实际结果与修复边界

- 同产品173def…/测试0193a6…：disabled-before191.11秒、disabled-after185.97秒、enabled-before166.78秒、enabled-after156.28秒均首次通过。before保留旧选择和云revision1；after在UI明确继续后上传，revision从1到2。初始云恢复内容、账号密码包装/root/session及完整基线按上述方式实际验证；后续新增上传由独立客户端确认标签集合和组墓碑，不扩大为所有新增字段的单独断言。
- 静默窗口分别33672、33383、33733毫秒；这三项proxy请求入口序号均4到4。enabled-after允许正常读取，界面继续前入口4到5且只有允许的读/授权；无提前写快照。after强杀时实际主线程阻塞分别2.699/3.369秒，原截止保持。
- 默认独立备份after控制126.72秒通过；标准无故障云恢复两项也通过（flow157.45秒，总221.47秒），覆盖邮箱/恢复密钥、密码、取消/Home/重建、实际账号基线及新进程继续同步。四项云冷启动、四次预期中断、备份控制/清理、标准两项分别计数，不能把中断算成功JUnit用例。
- 全部API30 AOSP/非root/host四核/实际2028176KiB；PIN/锁屏、自有helper/AVD/ADB/后端及reverse清理通过。cloud无SAF夹具，清理明确不适用；runtime临时身份材料不分享。没有公开服务、TLS、外部邮件或物理设备声明。
- 首轮编译发现测试越过internal密钥边界，原失败和源码保留；改公开快照解密，没有修改生产API。独立审查又指出响应完成审计漏在途请求，改为入口与响应两套序号；真实HTTP部分body/上游失败及旧屏障5项通过，Python70项与CI语法通过。复核未确认新增P0-P2，范围为具体修复，不是全面安全认证。当前主程序/APK未变，归档源码未独立重建。
