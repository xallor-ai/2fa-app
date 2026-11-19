# R8 应用锁与独立 UID 验证

> 历史专项（2026-11-12）：当前target37、SystemUI数字凭据适配和API37保护流程见[依赖与目标平台升级](dependency-target-upgrade-2026-11-18.md)。本文件的API30旧驱动结果保留原范围。

2026-11-12。同一临时签名R8产品8a5237…在API30补齐应用锁开启后的限定生命周期与取消保护变更验证。没有改产品源码或重新构建产品；新增/重构的是独立驱动、宿主门禁与CI入口。不等于完整release账号/网络/备份恢复、高版本或真机验收。

## 实际路径

独立 `com.xallor.device.tests` UID10132操作产品UID10133，实际产品debuggable/allowBackup/cleartext均关闭。通过正常界面暂时关闭默认应用锁、录入公开RFC6238种子，再经设置开启应用锁并完成系统PIN。保护开启后编辑别名并用独立Java HMAC核对当前OTP。

实际打开账号迁移二维码/URI后Home离开，返回系统认证。错误PIN000000出现真实系统错误且无令牌、搜索、OTP、URI或二维码表面；取消认证后仍为锁页。正确PIN后恢复同一进程，OTP一致，旧迁移预览清除。宿主/驱动均未改变系统时钟、生产FLAG_SECURE或业务期限。

随后真正force-stop并确认PID消失，新PID认证前仍不展示敏感表面，正确PIN后别名与OTP恢复。再取消“关闭应用锁”的系统认证，当前开关保持ON；额外再次force-stop，在第三PID中要求PIN、核对OTP及设置ON，才确认保护持久保留。PID2269→2382→2450，四次正确PIN输入、一次错误、两次取消；真实密钥使用/读回的外部UI结果提供成功证据，不只按输入次数判成功。

驱动只用UI、公开包信息、am start/force-stop和pidof等系统命令；不读产品私有文件、不加载产品测试hook、不解密产品密文。Keystore持久性是通过真实认证与冷进程外部行为验证，不称独立密文/完整私有记录oracle。系统PIN由专用模拟器的既有测试租约预设，不是手机新PIN设置流程；该设置流程有[独立记录](android-recovery-pin-setup.md)。

## 输入、结果与回归

- 产品：`8a52374bcf69b3b3f2268e478bc6a5525a7f78a29aa1dfd248fb28356a0a37b8`，复用原临时签名产物。相对原生产基线a2229294…的所选Android产品/构建输入无变化；不是本轮全量新构建或正式签名。
- 最终驱动：`3d2a8dd21dca4fb57df34c76034c7735cfbd7b473b14fab17659f3d99ea9c00a`。初始驱动dce273…仅用于保留失败。
- 开锁路径1项JUnit40.22秒，host56.44秒、含启动清理122.45秒通过；API30 AOSP/host GPU/4核、非root shell2000。
- 同包原OFF流程1项JUnit26.928秒，host32.06秒、外层70.75秒通过：独立OTP/编辑/冷进程、真实跨UID URI/720px PNG自动grant只读接收、删除撤销。读取1471ms，不移用旧包计时。
- 两组均健康门禁通过、自有AVD/隔离ADB退出、测试生产安装卸载；保护流程还移除本轮PIN并回读恢复原disabled=true，驱动安装可保留供后续专用测试。未改宿主共享剪贴板设置。
- 两次驱动严格构建分别1分56秒/1分22秒。153项工程脚本中152项通过/1项符号链接权限跳过；5项新proof反例包含拒绝UI-only取消证明。三份workflow通过actionlint，新增release-lock步骤及上传，未执行远端CI。未重跑App/JVM后端或完整本地设备矩阵。

`ReleaseUiDriver`只抽取原OFF smoke的UI/RFC原语，OFF同驱动回归通过，不把重构当作新产品行为。protected门禁要求四PIN、三不同PID及全部拒绝/清理标记；旧OFF proof或仅当前开关的证明均不能接受。

## 失败、治理与范围

首轮dce273…在cancelled-return失败：一次Back没有完成PIN/IME/底层系统认证的取消，JUnit39.905秒、host51.45秒/外层104.31秒，健康和安装/PIN/AVD/ADB清理通过。改为真实Back、若PIN仍在则再Back，并在实际SystemUI取消背景出现时点击；仍严格要求PIN与底层prompt消失。最终两次取消实际trace均为Back+Back-after-IME，未触发备用背景点击；没有通过延长业务预算或跳过取消来绿灯。

独立审查RL1（P2）指出取消关闭锁后只看当前开关与已解锁OTP不能守护持久性；已加第三PID/真实PIN门禁/OTP与新进程设置验证，再以最终新包完整重跑，不追认旧弱证明。

补强包首次重试在2.41秒因磁盘不足启动退出，零安装/零JUnit，不计业务失败或通过。只清理本工作区中一个未完成SDK下载575767786字节及不再使用的Gradle8.13镜像ZIP136983045字节，共712750831字节；先核验绝对路径、普通文件、独占打开、版本/时间/摘要并记录前后空间。保留安装工具/镜像、AVD、源码、构建输出、证据和旧交付，然后按原配置重试，未放宽模拟器门禁。

证据 `evidence/release-lock-2026-11-12/` 保存initial/final输入与两驱动/产品副本、失败/成功JUnit/侧车摘要、PIN/健康/资源清理与缓存治理记录。final-inputs是运行前快照，其deviceAccepted=false不是终态；终态见device-validated及off-regression。有限独立只读审查不构成安全认证。

复现需专用、无个人数据的xallor_模拟器；宿主拒绝替换已存在的生产包，也不清理个人真机：

```powershell
python scripts/android_emulator_tests.py --avd xallor_api30_aosp --suite release-lock --app-apk deliverables/2026-11-12-release-transfer/xallor-local-release-0.1.0-dev.apk --gpu host --memory 2048 --cores 4 --reset-test-data --output evidence/new-release-lock
```

公网账号/SMTP按用户要求暂缓，无真机，API35仍未接受。完整release后端/恢复组合、物理生物识别及正式发布条件仍待验；本阶段不标记T03或完整目标完成。
