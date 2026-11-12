# 云恢复身份方式与提交中断验证

2026-11-12—13。补充 T02 的恢复提交边界：邮箱验证码＋恢复密钥与密码两种方式，同步开/关及选择记录提交前/后，共八项。真实 API30 AOSP、非root、系统PIN、Keystore、安装的 Compose、CIO/SQLite/Angus与loopback SMTP；强杀的是实际应用进程。没有新增生产故障开关，也没有修改产品代码、证书校验或用户交互。

## 输入与实际结果

产品 Debug APK 为 `6c65f9da69078467371d3b6ae9422952407d1e30ed561e77689d902ea0366144`，本轮未改未重建；新测试 APK 为 `9345154ee08a36b27f6e5a349aecedd54ae2c74f3963f9fbad5de0192aea5719`。最终严格单worker构建2分51秒，仅重新生成测试包；此前PowerShell参数未引用的1分1秒失败与首次3分26秒编译（补强冷读断言前，未执行设备）分别保留。

| 身份方式 | 同步 | 切点 | 外层秒数 | 冷JUnit秒数 | PID |
|---|---|---|---:|---:|---|
| 邮箱＋恢复密钥 | 关 | before | 194.12 | 45.633 | 2238→2716 |
| 邮箱＋恢复密钥 | 关 | after | 207.78 | 54.624 | 2233→2708 |
| 邮箱＋恢复密钥 | 开 | before | 182.0 | 51.838 | 2220→2613 |
| 邮箱＋恢复密钥 | 开 | after | 131.08 | 19.642 | 2194→2602 |
| 密码 | 关 | before | 168.95 | 44.222 | 2203→2645 |
| 密码 | 关 | after | 161.89 | 53.355 | 2207→2591 |
| 密码 | 开 | before | 150.47 | 42.596 | 2181→2553 |
| 密码 | 开 | after | 126.86 | 17.475 | 2226→2597 |

八项全部首次通过，总外层1323.15秒；每项包括一次预期force-stop中断和一个通过的冷进程JUnit，不计为16个通过的JUnit。实际日志选择 Google SwiftShader/GLES3，四核2048MiB，非root adb UID2000；不是host GPU结果。六个禁止自动同步的窗口均超过32秒，入口审计无新增应用同步请求；enabled-after允许读/授权但不允许提前写。四个after切点均在原12秒主线程冻结期限内强杀，实际约2.029–2.958秒；没有延长期限。before云revision保持1；after只有明确继续UI操作后才从1增为2。

## 核对内容与边界

邮箱方式通过真实SMTP验证码及原生输入建立身份，先要求UNLOCK、无预览/令牌、应用仍锁定且未安装账号；再提交格式合法但错误的恢复密钥，必须拒绝解密，最后用真实恢复密钥进入预览。host拒绝方法缺失/混用与伪造非布尔负向证据。非法格式和错误验证码由下述标准专项另行覆盖，不能把它们说成到达了提交切点。

提交在真实生产FileChannel锁上等待，测试APK的独立app_process持锁；after另外在实际提交前冻结原主线程，在提交后、UI回调前强杀。旧选择/候选文件、完整旧密文、不同PID、实际Keystore解包与完整令牌参数、组/别名/图标、组墓碑、完整同步基线、包/root/session/同步偏好一起核对。关闭同步时仅启用一份经逐文件指纹匹配的私有密文副本来读取基线，实际库保持关闭且指纹不变。

原密码切点断言要求无持久化recovery；邮箱方式必须保留加密恢复密钥，完整导出与fixture相同，存储恢复密钥可解包真实云快照。两种路径均额外验证密码包装与fixture恢复包装能解密完整初始文档。此处使用生产账户/加密API，不是独立密码学实现。after后续新增上传由peer检查内容集合，不扩大成每个新增字段的独立oracle。

同一APK的标准云恢复两项另行通过：115.269秒与17.073秒，flow143.91秒、外层199.12秒，PID2208→2481，10次系统PIN。实际包含错误邮箱码、非法格式恢复密钥、邮箱身份不能解密、错误/取消、Home与Activity重建清预览、真实held响应取消、邮箱/密码各自恢复、关闭后再启同步及冷进程继续。它回应当前候选的负向覆盖建议，不声称在邮件HTTP验证途中执行了选择切点强杀。

默认独立备份after控制首轮132.56秒被原post-force-stop截止门禁拒绝，不能计为成功中断/冷恢复。原marker显示主线程起点89712、截止101712、提交后95435，但当时未保存killed_at，无法证明精确强停时间或唯一根因。健康、文档/PIN/进程清理通过，原失败完整保留。

随后仅给host增加强停前后uptime/host耗时落盘，位置在原判定前，未改变ADB次序、12秒期限或250毫秒余量，未重建APK。诊断版默认备份控制131.73秒通过，冷JUnit10.638秒/PID2213→2558，强停观测耗时953毫秒，kill观测距原冻结起点3789毫秒；真实SAF文档/系统PIN/完整冷读与清理通过。它证明此明确执行，不关闭首轮未定位的时序风险。原八项绑定inputs脚本快照；新控制绑定diagnostic-inputs，不能写成八项均用诊断版重跑。

本阶段总计11个通过的设备JUnit（8冷矩阵＋标准2＋默认备份冷1）、9次已验证切点中断、1次未获接受的原备份控制；各自结果不能相互覆盖。

160项工程脚本中159通过、1项跳过（本轮非verbose日志未列出跳过名称，不据此断言具体原因）；新增方法/负向证据反例通过。三个workflow的actionlint通过，CI矩阵已扩为两method×两sync×两cut八项，但远端未运行。静态16模块/源码边界通过，不是秘密扫描或功能认证。

## 复现与保留范围

```powershell
. ./scripts/dev.ps1
./gradlew.bat --dependency-verification strict --max-workers=1 --no-parallel :app:assembleDebug :app:assembleDebugAndroidTest :server:deviceHarnessClasspath
python scripts/android-recovery-crash-tests.py --avd xallor_api30_aosp --recovery-source cloud --cloud-method email-recovery-key --cloud-sync disabled --cut before --gpu swiftshader --reset-test-data --output evidence/local/email-cut-before-off
python scripts/android_emulator_tests.py --avd xallor_api30_aosp --suite cloud-key-recovery --gpu swiftshader --reset-test-data --output evidence/local/cloud-standard
```

仅使用允许清除的专用AVD。另三项邮箱及四项密码以method/sync/cut切换，输出必须为空新目录。备份默认入口仍不需要传cloud参数。原始日志、方法与切点证明、入口/响应审计、云状态、源/APK摘要和限定只读审查在 `evidence/cloud-email-cut-2026-11-12/`；runtime目录含临时身份/数据库，不加入可分享证据包。

尚未证明邮箱验证/解密HTTP响应在锁定或身份切换后晚到的全部组合、云恢复损坏/缺失选择、高版本/真机/物理生物识别、完整R8账号网络、断电或写满。既有host GPU native crash P2保持未解决。没有使用用户暂缓测试的公网账号/SMTP、部署或发布，完整T02与整体目标仍未验收。
