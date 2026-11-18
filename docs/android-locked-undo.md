# 应用锁下删除与撤销到期

## 当前 Compose 1.12.1 验证边界（2026-11-19）

新版 Foundation 在 detached semantics action 内先读取节点局部值，可能在 App 回调之前抛错；当前测试不再重放已移除的复制/撤销节点。仍保留附着节点的真实 UI 复制正例、真实 PIN 和原始十秒期限。实际 App 入口的同 ID 取码先有未锁定正例，锁定后返回 null；原 operation 的 `model.undo` 必须在原截止前执行，锁定拒绝不触发完成回调，旧 SecretBytes 关闭、文档清空及锁定/取消认证期间密文字节不变的断言保留。

解锁且原窗口已过后调用同一 operation，等待现有 15 秒观察预算内的真实完成和非 busy/无错误，再核对存活 ID、原墓碑 operation、pendingUndo/UI 缺失及独立冷进程结果。完成回调表示请求完成，不表示恢复；成功无恢复操作可能重写加密日志，因此不要求该次调用后密文字节相等。窗口返回测试先保留正常 UI 撤销正例，再观察另一 operation 的自然 UI 到期和清理（原截止后最多 2500 毫秒），之后才调用已过期的实际入口。

两份撤销回执升级为 `windowProofVersion=2`，要求 `guardBoundary=live-app-entry`、`detachedReplayUsed=false`、相应真实正例/锁定拒绝及 `expiredNoopCompleted` 字面布尔字段；宿主继续核对原有时间链，拒绝旧版和缺证明回执。11-19 当前测试APK已在API30真实系统PIN下通过两套场景各2项（主流程及独立新进程），原期限、关闭密钥、逻辑状态、密码与设置清理均核对；结果见本轮升级证据目录，不能扩大为全部锁组合或物理生物识别。下文均为 2026-11-12 历史实现和证据，保留原成功/失败及旧回调方法，不代表本轮新版框架已通过。

## 历史范围（2026-11-12）

范围：T05的一项限定组合。生产代码和产品APK保持前轮`5b2181…`，新增的是实际设备测试、独立进程验证及驱动门禁；不是完整T05或正式安全认证。证据位于`evidence/locked-undo-2026-11-12/`。

## 验证的实际路径

专用API30模拟器设置真实系统PIN，用正式UI创建受保护的GitHub令牌和另一条仍存活的Notion令牌。捕获Notion真实复制回调，先写入非验证码哨兵，再验证同一回调将其替换为已知Notion夹具在实际点击时间窗口内的验证码并标记敏感。期望值复用已单独验证的OTP核心，不冒充独立密码学算法复算。

通过正式UI删除GitHub，读取实际已加载文档中的operation、稳定ID和原始startedElapsed，捕获真实撤销回调。Home使应用锁定后，验证令牌/分组/撤销UI状态清空、实际文档置空、持有的旧撤销SecretBytes容器已关闭。测试只读反射观察现有文档和容器，没有注入时钟、政策、数据或替换生产密钥，也不宣称整个堆已擦除。

在真实主线程内，紧邻三次受控调用（旧撤销、存活令牌旧复制、model.undo）前后记录elapsed时间，两个值必须仍在原10秒内。锁定期间没有完成回调，也不改变真实`vault-state/state.bin`字节。此处是受控迟到回调验证，不冒充自然发生的点击竞态。

让真实时间越过原10秒，期间不重置时钟或延长产品期限。重新进入应用取消真实PIN，仍锁定且密文不变；在已经回到前台时再次调用存活令牌回调并立即检查哨兵，避免用后台剪贴板限制掩盖复制缺陷。随后实际PIN解锁，只剩原Notion ID/名称/参数，GitHub原ID及operation仍为唯一墓碑，pendingUndo与撤销入口均消失。宿主再真正force-stop主应用，新的instrumentation/Activity进程用真实PIN重开加密保险库，核对同样的删除及存活项。读取的是实际生产加载结果，不是独立存储解密oracle。

## 审查与证据门禁

最早两阶段实测通过，但复制回调取自已经删除的令牌，且回调时间仅在主线程块外检查；该记录不证明锁定导致拒绝，也不证明调用实际发生在原期限内。独立审查指出LU1/LU2两个P2测试门禁问题：排队后可能已过期，正向对照也可能误接收旧的敏感6位剪贴板。原记录和审查快照保留。

修正为仍存活Notion、非验证码哨兵/正确夹具期望值、主线程紧邻时间戳，以及前台仍锁定的第二次复制调用。独立限定复核无确认剩余P0–P2，仅叙述审查，没有执行主窗口的设备测试。宿主`verify_locked_undo_window`要求明确版本、complete/字面true、整数测量与完整时间链；缺测量的旧成功、迟到/跨期限调用、尚未到期观察、反序和真假字符串均拒绝。新增5项可运行Python反例，工程总80项通过。

加强版`final-run`两阶段真实测试通过：主线程调用在原started之后2567毫秒、观察到期为10107毫秒，PID2175→2312；总100.47秒（flow49.30秒）。其产品包为5b2181…，测试包2144f6…；后续仅调整失败说明避免断言打印剪贴板内容，最终复验回执单独保存，不覆盖这条记录。

最终`private-failure-final`两阶段通过（118.58秒总，flow60.17秒）：原started80375，主线程调用83091–83092，实际到期观察90480；PID2174→2345，真实PIN2+1。产品SHA-256`5b21812588446b493529e9d25ae20cd32ba688bcedd4d9e5c3c0787c7ad45333`不变，最终测试包`2116f7632f58fcd3b719843524a6f62a1936b76e9901caa769416e4015af696d`。当前宿主严格门禁还实际拒绝了最早缺测量的旧成功记录，并接受加强后的记录；这是纯宿主验证，不另计Android测试。后续失败说明去内容及校验函数抽取/类型收紧不冒充审查窗口重新执行过的设备或代码检查。

共享认证驱动的原有`auth`1项和`key-recovery`3项分别通过（139.78/142.70秒总，flow90.00/86.22秒），测试包2cbd68…；不得称为新版测试包的全量重跑。包括真实PIN/权限/导出、无安全锁屏前置检查、实际Keystore alias失效、SAF独立备份和冷进程恢复。各次健康、PIN/锁屏设置、自有AVD与私有ADB清理通过。CI新增独立suite并经actionlint检查，未远端执行。

```powershell
. ./scripts/dev.ps1
./gradlew.bat :app:assembleDebug :app:assembleDebugAndroidTest --no-parallel --max-workers=1
python scripts/android_emulator_tests.py --avd xallor_regression_diag --suite locked-undo --gpu host --memory 2048 --cores 4 --reset-test-data --output evidence/local/locked-undo
```

上述到期用例不代替原窗口内恢复；该路径由下面独立专项补充。删除写入在途强杀、同步/资料扩展迟到回调的其余锁组合、高版本/真机及release仍未覆盖，更多范围见`closeout-todo.md`。

## 原窗口内真实解锁与UI撤销（2026-11-12）

新增`locked-undo-window`独立suite，证据在`evidence/undo-return-window-2026-11-12/`。首次正式UI通过URI添加SHA256/8位/60秒的GitHub公开凭据，并添加Notion存活项。删除GitHub后实际Home锁定、真实系统PIN返回，重新观察到的pendingUndo必须保持原operation、startedElapsed与稳定ID；在原截止前正常点击已安装UI的撤销按钮。随后核对原GitHub ID、服务/账号、原参数、完整公开密钥、空别名/分组/图标，以及Notion ID不变；墓碑与pendingUndo消失。

再次删除同一GitHub，必须生成不同operation和更晚started；第二次PIN返回也不能重置其原时间。先等待入口自然消失，再只读确认pendingUndo已自然清除、原墓碑和Notion正确，最后才执行受控过期回调/model.undo并复核不复活。UI/清理有原截止后2500ms的观察预算，用来容纳刷新/IO；该预算不延长任何撤销业务期限。真正force-stop后用新PID/真实PIN重开，仍核对删除最终状态。没有替换时钟、延长期限或重试业务；测试/机器太慢错过10秒则失败，不改产品窗口求通过。

首轮两阶段通过（总99.59/flow53.27秒，测试1bc064…），但当时只在过期调用前观察UI消失，尚不能排除调用本身触发pendingUndo清理。审查UW1指出这一P2证据缺口，原范围记录保留。修正后自然最终状态检查必须在过期调用之前，宿主严格验证时间链与版本；缺测量、反序、跨原截止、真假字符串、清理观察超预算均有5项纯Python反例，工程总85项通过。独立限定复核无确认剩余P0–P2，没有运行设备或证明整个产品安全。

补强后两阶段实测通过（总119.56/flow62.97秒）：A原started77775，UI点击86495–86526（原窗口内8.751秒）；B原started87111，第二次返回94831，入口97890自然消失、快照/墓碑/存活项97971已自然完成清理，之后97999–98000才调用过期操作。PID2195→2348，真实PIN3+1。产品SHA-256仍为`5b21812588446b493529e9d25ae20cd32ba688bcedd4d9e5c3c0787c7ad45333`，测试为`91ce76bc4fa97fc62bc52cc1100395bf289fbc1aa2d97665393ab12467972c16`。前后单调时间包围正常UI点击，不冒充精确到回调内部的独立探针；实际恢复内容另外由断言核对。

```powershell
python scripts/android_emulator_tests.py --avd xallor_regression_diag --suite locked-undo-window --gpu host --memory 2048 --cores 4 --reset-test-data --output evidence/local/locked-undo-window
```

本轮没有产品main改动，App单元测试/完整本地/云端/正式release未重跑；不能继承到这份新测试包。只读反射仍是实际加载文档观察，不是独立密码学解密oracle。原锁定期间到期模式的同包回归另按真实回执记录；CI仅配置与语法检查，不代表远端已执行。


同包`final-locked-undo`旧模式回归两阶段通过（总121.59/flow61.48秒），锁定调用在原2812毫秒内、观察到期为10102毫秒。连同首轮、补强轮，三次系统健康、PIN/锁屏设置、自有AVD/私有ADB清理均通过；宿主剪贴板共享保持原true且未写。初次与最终运行、两个测试APK及各自输入分别保留，不以缺自然清理测量的旧报告充当新门禁通过。
