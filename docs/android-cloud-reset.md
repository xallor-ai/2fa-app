# 两台 Android 清云与旧会话回传

2026-11-11，API30限定场景已通过，实际记录见 `evidence/cloud-reset-android-2026-11-11/attempt2/`。产品APK仍为173def…；本阶段增加测试与观察能力，没有修改产品或正式服务端代码。应用锁关闭，不能替代系统锁、进程强杀、更多系统或发布验收。

## 实际操作

两台独立AVD保持同时存活，经过同一真实CIO/SQLite/SMTP后端。A经UI添加两条公开凭据并上传，B独立密码登录下载；比较身份、包装摘要、稳定ID及完整持久化字段。主机只控制命令屏障和服务连接，不代替设备发送清空、授权或快照写入。

1. 切断B的服务连接；B经详情页修改一条令牌并观察真实网络错误，本地修改保留。
2. A在云端副本页执行清空；本地字段、秘密和设备包装保持。只读数据库确认generation改变、epoch加一、revision归零、授权清空且无密文。
3. B恢复连接，旧会话经原生“恢复同步/确认恢复同步”被真实403 `sync_reauthentication_required` 拒绝。不是以泛化错误或等待超时推定拒绝。云端仍为空，本地修改保留。
4. B密码重新登录，但不点击恢复确认；新会话族已建立、加密journal的resetTarget仍在，云端版本、禁用/确认状态、密文及授权均保持。只有后续明确点击“确认恢复同步”，才建立新代次的密文副本。
5. A携带自己的旧会话与旧本地副本继续，同样被代次拒绝；A重新登录也不能自动回传或改动B的新快照。A明确恢复后出现真实三方冲突，UI选择云端版本并确认，保留B的离线修改。
6. 主机从真实数据库读取最终版本，仅把公开版本元数据作为等待条件交给B。两端最终持久化版本、完整字段和ID一致，均经真实设备包装解钥后读取journal验证；密码、恢复材料和密钥不用于主机代写业务数据。

## 观察器边界

`scripts/android_cloud_reset.py` 使用SQLite `mode=ro`、query_only及单个读事务，校验account/vault作用域，记录密文存在与摘要而非原文。会话数量/代次只用于区分重新登录和同步授权；不导出访问令牌或会话秘密。读快照的保持条件不要求整份数据库字节不变，因为登录、限流等认证元数据可以正常更新。

测试代理只记录有界序号、方法、sync路径、状态码及白名单错误码，不保留请求体、头部或密文。审计窗口必须完整，旧会话拒绝必须是屏障后的POST `/v1/sync/authorize`、403、准确代次错误。两端拒绝按屏障串行触发，当前归属由序列证明；若将来并发触发，应增加显式请求关联。

所有控制接口位于 `server/src/test`，不进入正式运行分发包。SQLite夹具和模拟进程的Python测试只保护观察器/清理，不算Android E2E。

## 执行

```powershell
. ./scripts/dev.ps1
./gradlew.bat :app:assembleDebug :app:assembleDebugAndroidTest :server:deviceHarnessClasspath --no-parallel --max-workers=1
python scripts/android-concurrent-tests.py --avd-a xallor_api30_aosp --avd-b xallor_recovery_api30_aosp --scenario cloud-reset --memory 2048 --gpu host --reset-test-data --output evidence/local/cloud-reset-new
```

另用 `--scenario edit-delete` 回归原同时在线编辑/离线编辑对删除流程。CI已将两种场景分成两个不允许失败继续的矩阵项，保留各自报告；远端CI实际执行尚未验证。共享UI快照/解钥辅助已从旧场景局部方法提取，清云流程放在独立 `CloudResetScenario.kt`，设备动作仍通过真实控件完成。

## 已有结果与保留事项

清云场景两台各1项instrumentation通过，总527.12秒、共同存活250.72秒；epoch1到2，最终revision2，两端实际基线/字段一致。两次旧代次拒绝、两次仅重新登录不重建、本地保留、明确恢复及冲突选择均有UI/密文/SQLite/实际HTTP审计证据。两台非root、系统健康及全部自有资源清理通过。最终测试APK85f917…；真实代理2项、Python44项通过，独立审查在所读快照内未确认新增P0–P2，不能扩大为完整安全审计。

第一次尝试与另一窗口的本地回归发生资源重叠，主窗口核对自有PID、ADB端口及AVD名后主动结束仅自己启动的5554/5556实例，并保留取消/失败回执；不计应用业务失败或通过。另一窗口5580实例未被操作。SQLite工程夹具首次未显式关闭连接，导致Windows临时文件清理失败；修正夹具生命周期后44项通过，原失败日志保留。

同一85f917…测试包与新共享驱动的edit-delete也独立回归通过，总549.8秒。两种模式均使用173def…产品包，分别记录，不以编译或一种通过替代另一种。

同日独立完整本地回归在冻结173def…/9ae73b…包、另一API30环境执行17项，15通过、2失败：剪贴板描述extras为空、相机权限按钮缺失。尚未完成原因定位，不将清云专项替代完整本地验收；详见 `evidence/automated-local-2026-11-11/REPORT.md`。这两项需在继续发布验收前定位并验证，不能删除断言或直接归因于模拟器。
