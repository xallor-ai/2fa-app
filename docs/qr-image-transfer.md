# 令牌二维码图片的短期读取权限

本能力用于详情页的“复制二维码图片”。社区公开二维码保存到相册使用另一条路径，不受此缓存策略影响。用户交互仍为直接展示和点击复制，不增加身份验证页。

## 实现边界

- `QrImageTransfer` 在应用私有缓存 `qr-transfers` 中生成 PNG。写入大小上限 1 MiB，先写临时文件并同步，再发布随机文件名；编码失败清理临时文件。
- `ExpiringQrProvider` 保持 `exported=false`、`grantUriPermissions=true`。接收方必须拥有对应 URI 的临时授权；授权不代表可以写入，也不能绕过有效期。
- 文件名记录创建时的 boot counter、单调时间和墙钟时间。每次打开、查询元数据或 MIME 类型都检查原始 30 秒期限。重开进程不会续期；重启设备、时钟回退或任一时钟到期均拒绝读取，不依赖文件修改时间。
- 旧 `/transfer/` 路径不再开放。提供器启动时清理旧目录中的文件、新目录中的到期/异常/未完成文件，不递归删除或跟随链接。备份设备测试的公开文件使用仅 debug 存在的独立 FileProvider。
- 进程存活时保留原有剪贴板定时清除，且只清除仍属于本次复制的项。进程终止后不能承诺系统剪贴板文本及时消失；图片的新读取由提供器检查期限，物理缓存清理由下次访问或启动执行。
- 已经交给接收方的字节、已打开的文件描述符和接收应用另存的副本不能撤回。本机制不是远程擦除，也不保证针对被篡改系统或应用自身 UID 的保密性。

## 可复现验证

```powershell
. ./scripts/dev.ps1
./gradlew.bat :app:testDebugUnitTest :app:lintDebug :app:assembleDebug :app:assembleDebugAndroidTest :device-tests:assembleDebug :app:processReleaseMainManifest
python scripts/android_emulator_tests.py --avd xallor_api30_aosp --suite qr-expiry --reset-test-data --output evidence/local/qr-expiry
python scripts/android_emulator_tests.py --avd xallor_api30_aosp --suite local --reset-test-data --output evidence/local/qr-local
```

输出目录必须为空。两个设备套件串行运行，使用专用模拟器与自有 ADB，不清理用户设备或默认 ADB 服务。

7 项文件层 UT 覆盖期限边界、进程外重开模型、重启/时钟异常、文件修改时间、写入失败/上限、孤儿清理及路径/名称校验。独立设备套件为 3 项：2 项实际 ContentResolver/PNG/元数据/写入模式/异常 URI；1 项不同 UID 的授权、未授权拒绝、写入拒绝、SIGKILL 后原期限内重读、期限后授权仍在但拒绝读取，以及再次启动清理未访问的到期图片。

跨 UID 测试通过 debug 专用、签名权限保护的 `QrExpiryFixtureProvider` 创建公开 URL 图片；接收 instrumentation 启动后才请求生成和授权。`call` 内另外显式校验签名权限及调用 UID 的包名，再清除 Binder 身份执行应用自身操作。终止操作仅向夹具所在进程发送 SIGKILL，驱动必须观察到 PID 变化；不允许指定其他 PID。它不接收任意图片、路径或密钥，不访问保险库。生产二维码提供器始终非导出。release 合并清单必须不含夹具提供器、测试文件提供器或夹具权限，生成后执行 `scripts/audit-qr-manifests.py --output <报告路径>` 检查。

跨 UID 套件显式授予 URI 权限，不等同于所有系统剪贴板接收应用的自动授权兼容性。实际详情页复制图片、PNG 解码和备份文件操作仍由独立本地 15 项回归覆盖。API/设备、APK 哈希、失败尝试与通过范围以对应 evidence 报告为准；不把模拟器测试称为真机或全部剪贴板生命周期验收。

## 验证状态

API 30 第五轮专项 **3/3 通过**，含真实进程终止、期限内重读、期限后权限仍在但读取被拒绝，以及重启清理。对应 27 项 App JVM 测试通过，lint 0 错误/15 警告；后续仅 debug 夹具/接收测试重建，未重跑 JVM/lint。同一最终 APK 的本地 **15/15** 回归及 force-stop 冷启动恢复通过（instrumentation 250.592 秒、flow 270.2 秒、专用 AVD 总 371.0 秒），非 root/健康/自有进程清理通过。精确构建与哈希见 `../evidence/qr-expiry-2026-11-02/README.md`（外部历史证据目录）。

前两次在完成种子 instrumentation、启动接收 instrumentation 后检测到授权缺失；不把这种失败当成到期保护有效。第三次将生产提供器设为导出的尝试被未授权读取负向测试拒绝，已撤回。第四次授权读取/未授权拒绝/只读检查通过，但外部 kill 命令未改变 PID，整体失败。第五次 debug 夹具自终止并验证 PID 变化后才接受跨进程结果。失败报告全部保留，不作为验收通过证据。


## 2026-11-12 R8二维码/URI真实接收补充

当前临时签名R8 8a5237…由真实UI复制URI/PNG，前台独立UID无需显式grant即可打开720px PNG并解码为同一URI；WRITE权限/写入拒绝，1531ms内读取成功。该路径不读取保险库或使用debug夹具，合法授权provider图像读取不称作私有目录绕过。成功路径清除匹配的剪贴板项，异常路径清理不保证；不继承debug的到期/SIGKILL专项为release实跑。精确证据与其他限制见[发布验证](release-validation.md)。
