# 无锁屏恢复：设置 PIN 后返回

2026-11-12。T10中的无安全锁屏→设置PIN→返回独立备份恢复路径，在单台API30 AOSP模拟器限定通过。产品代码未改，现有生命周期与保护检查满足本轮实际场景；不代表云端同路径、更多系统/OEM、生物识别或完整T10验收。

## 流程与证据

`KeyRecoveryPrerequisiteTest` 增加显式setupPinReturn模式，只允许fresh-reset、debug、空账号origin及空noBackup的公开夹具。真实Keyguard最初没有凭据，既有加密旧库缺少设备包装，应用锁保持开启。原前置逻辑通过受控API放入并解密公开备份，验证无锁屏时晚确认和包装器仍拒绝、无新目录分配；这部分不是从头到尾UI操作。

随后点击实际“设置手机锁屏”，进入Android Security Settings，UIAutomator通过Screen lock→PIN→两次输入→确认/Done建立公开测试PIN。没有用ADB set-pin代替此新流程。回到同一MainActivity与ViewModel，真实Keyguard变为安全状态、onPostResume自动重查后解除前置阻挡，应用锁仍开启、旧预览清除、旧密文及未分配状态保持。没有测试代码直接调用刷新函数代替生命周期回调。

重新通过真实MediaStore Downloads/DocumentsUI选择公开加密文件，输入备份密码并确认恢复。实际创建/验证新Keystore保护，读取当前被选择的新目录，完整VaultCodec编码与原备份解密结果逐字节比较，原6个密文/锁文件摘要仍相同，原根包装仍未出现。比较使用生产编解码与真实磁盘/Keystore，不称独立密码学oracle。

宿主在两段instrumentation之间force-stop，PID2216→2452；新进程通过系统PIN打开当前库，再次认证获取密钥并完整读回，与前段公开基线规范摘要一致，原旧密文再次保持。主段有4次系统认证输入，新进程2次；完整密钥/内容断言提供操作成功证据，不单以输入次数判定成功。Settings返回有对象assertSame；恢复后从当前RESUMED Activity读取，但未另加assertNotSame，最终不同PID是独立持久读取证明。

## 凭据与资源

新增UiCredentialLease，先保存原锁屏disabled并验证原先无凭据才armed；结束时仅接受已知公开PIN验证成功后带--old清除，或确认仍未建立凭据。未知凭据拒绝清理，失败否决整轮；仅在专用、无其他操作者的模拟器使用，不承诺任意共享设备并发归属。5项纯host测试覆盖创建后失败、创建前失败、已有凭据、未知新凭据和清除失败重试；未额外制造Android设置过程强杀来实测全部失败组合。

新路径终态testPinRemoved/lockScreenControlsRestored=true，原disabled=true已恢复；后续原恢复回归的真实Keyguard无凭据前置也通过。自有模拟器/隔离ADB退出，宿主共享设置原样保持，系统事件没有ANR/crash。只清理本次MediaStore URI，缓存公开备份由原测试finally删除但未核验delete返回，不声称所有临时字节均已审计清除。

## 输入与运行

- 产品debug：`6c65f9da69078467371d3b6ae9422952407d1e30ed561e77689d902ea0366144`，保持原包。
- 测试：`faa49857770631c33a4cadf084601fb8b4be7327c4c786ffc6d83ec03da5cd71`。
- 严格构建3分12秒，单worker、JDK17；无产品/依赖改动。
- 新流程2项JUnit分别56.596秒/16.8秒，host99.84秒、含启动清理163.8秒，首轮通过。
- 原key-recovery同包3项回归：host94.59秒、外层149.08秒，健康/凭据清理/资源退出通过。其系统PIN通过既有shell租约预设，不混称该旧回归也经设置界面创建。
- 138项工程脚本测试通过，包含5项租约与3项proof反例；三份workflow actionlint通过，新增CI入口和上传路径，未执行远端CI。

复现：按本地工具说明构建debug及AndroidTest，选无个人数据的专用AVD与新证据目录：

```powershell
python scripts/android_emulator_tests.py --avd xallor_api30_aosp --suite key-recovery-pin-setup --gpu host --memory 2048 --cores 4 --reset-test-data --output evidence/new-pin-setup
```

使用API30英文Settings选择器；不能据此推断其他系统语言和厂商页面通过。未重跑App单测/完整本地/release；公网账号/SMTP仍按用户要求暂缓，无真机。源码、APK副本、JUnit、proof及摘要在 `evidence/recovery-pin-setup-2026-11-12/`；initial-inputs是运行前快照，不替代终态receipt/summary。独立窗口限定只读审查未确认P0–P2，不是helper认证、全仓安全或全部恢复流程通过。
