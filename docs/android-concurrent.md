# 两台 Android 同时在线的同步验收

2026-11-11限定场景已通过。新增 `TwoDeviceRecoveryTest` 的online-a/online-b流程及 `scripts/android-concurrent-tests.py`，复用现有真实CIO/SQLite/SMTP后端、生产账号/同步控制器、独立AVD及系统Keystore。结果以 `evidence/concurrent-android-2026-11-11/attempt3-reviewed/` 为准，不代表全双设备矩阵验收完成。

两台模拟器从测试开始至最终状态比较均保持存活，分别运行各自的instrumentation和真实Compose界面。主机不替任一端写云端快照，不复制保险库/Keystore/根密钥；只提供公开测试账号材料、命令屏障和真实网络控制。两端Android ID和包装摘要必须不同；各端整个流程PID和包装摘要不变。应用锁明确关闭，本专项不替代系统认证、冷进程或真机验证。

## 场景

1. A经UI添加两条公开测试令牌并密码登录上传，B独立密码登录自动下载；比较原稳定ID。
2. 两端打开同一条令牌的详情页，输入不同名称的草稿。仅A经过测试代理；代理先向真实服务获取head，再暂缓实际HTTP响应。核对实际200响应、scope/原baseline版本、请求ID和代理测得的持有时间；B加密journal已确认更高revision且无pending后才释放。两端同步偏好保持开启，通过UI同时保存；代理须确认响应体写出完成、未超时，持有时间小于12秒，不修改生产客户端15秒读取期限。服务端写出不单独证明客户端已解析，后续客户端真实冲突流程另行断言。
3. A展示真实三方冲突，经原生页面明确选择保留两份及重复项全部保留，再确认同步。B自动接收，比较三条令牌完整ID/名称映射，不能用HTTP客户端代替B。
4. 主机仅移除B所用的ADB reverse连接，B经UI编辑原ID；必须观察到生产客户端真实网络失败。A仍在线，经UI删除同一原ID并等待真实撤销期限结束、自动上传成功。
5. 恢复B的实际连接，B在删除/编辑冲突中明确选择本地，并保留所需重复项；保留编辑使用新ID，原ID不可复活。A自动下载，比较最终映射；两台设备均独立用真实设备包装解钥，重读加密journal，确认原tombstone保留、原ID不存在、令牌密钥/算法/位数/周期未变。未修改条目的账号、服务、图标/分组及参数与合并前快照一致，UI与磁盘名称一致，两端完整元数据相同，不能仅以相同ID数量认定收敛。

两端操作由真实界面完成，读取ViewModel仅用于等待/断言，最终磁盘读取用于验证密文落盘。写命令文件不直接改业务状态；暂缓响应和连接断开只在测试后端/专用模拟器范围内发生。该离线条件是账号服务传输不可达，不宣称物理无线电关闭。

## 执行与证据

```powershell
. ./scripts/dev.ps1
./gradlew.bat :app:assembleDebug :app:assembleDebugAndroidTest :server:deviceHarnessClasspath --no-parallel --max-workers=1
python scripts/android-concurrent-tests.py --avd-a xallor_api30_aosp --avd-b xallor_recovery_api30_aosp --memory 1024 --gpu host --reset-test-data --output evidence/local/concurrent-attempt1
```

必须使用两个未运行的独立 `xallor_` AVD及空证据目录。只清空指定模拟器中的debug应用。可请求每台1024/1536/2048MiB，但模拟器可能提高内存下限；以guestMemTotalKiB和实际启动日志为准。首轮本机虽请求1024，SDK实际提高至2048，不能宣称是1GiB运行。CI配置请求API30 AOSP、1536MiB/四核/SwiftShader；远端作业尚未执行。

每台保存阶段回执、原始instrumentation输出、截图及设备SHA、系统健康和清理结果。只有两端业务、身份/PID、前后APK摘要、最终系统健康、自有模拟器/后端/隔离ADB与reverse清理全部通过，根receipt才可通过。失败不生成成功业务声明，失败截图/诊断应保留。任何am_anr/am_crash拒绝验收，不重启同一运行来掩盖失败。

屏障文件先写临时文件再原子重命名，不允许读到半份JSON。单次只读ADB探测超时只记录观察失败，在原阶段总期限内观察同一自有设备/worker；不重启、不清事件、不重复业务提交。整体期限不因此延长。异常清理对模拟器和instrumentation分别执行有界wait/terminate/kill，即使其中一项失败也继续其他资源和回执。原生测试已经生成的失败文件会尝试导出，未生成时不伪造截图。

`runtime-test/`是临时测试数据库/认证材料，不包含在CI证据上传中；输入文件在结束时移除。APK和源码需与实际结果绑定。清云后旧客户端已由独立[cloud-reset场景](android-cloud-reset.md)补验，新共享驱动下本页edit-delete再回归通过（549.8秒）。两种模式分别进入CI矩阵，不互相替代。应用锁组合、在途强杀、外网邮件/TLS、高版本和完整release仍待验。

## 实际结果与失败保留

- 首轮 `attempt1` 2台业务通过，290.84秒；独立审查随后检出清理超时、响应屏障证明及最终字段断言三项P2缺口。保留其原源码与测试APK，不把首轮通过当作加严版通过。
- 修复后代理真实HTTP测试2/2：未认证401响应与认证200响应、scope/版本、请求ID/计时及写出状态。Python工程测试40/40，包含清理二次超时不跳过worker/回执、503/错误身份/未写出拒绝、同一进程的只读观察超时。
- 加严构建首次缺少AuthJson导入，编译拒绝；修正后成功。第二轮 `attempt2-reviewed` 在draft屏障的只读ADB探测10秒超时，按失败保留（192.78秒）；两台系统健康、所有自有资源清理成功。未视为应用业务失败或通过，也未证明其环境根因。
- 补齐观察语义及原子屏障后，`attempt3-reviewed` 两台真实instrumentation均1/1通过，总304.58秒，共同存活163.33秒。代理取得revision1的200 head，B确认提交revision2后释放，实际持有3.941秒且响应体写出完成；两端原PID/包装保持，最终完整元数据、未修改条目、密文重读与原tombstone断言全部通过。系统健康及backend/两AVD/隔离ADB/reverse清理通过，两张最终截图已查看。

产品APK仍为 `173defd6f95793d189dfbce21898afd4b0e962fe2d1ea6520d187053f41291be`，本阶段未改产品源码。最终测试APK为 `9ae73b87ba2a4e4fc2e8746762de7ffdd4c8e64cfeb767251a9871ff4793d5ad`。最终请求每台2048MiB/四核/host，实际各2028176KiB，非root。新CI作业/actionlint已配置通过，远端执行未验。
