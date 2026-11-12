# 损坏备份的 Android 恢复界面验收

后续补充：本阶段所列“无锁屏设置PIN返回”已由[独立专项](android-recovery-pin-setup.md)在API30限定验证；下述损坏文件证据仍只覆盖其原候选和范围。

2026-11-12。T10中的四类损坏输入已在单台API30 AOSP模拟器限定通过；磁盘写满、断电、无锁屏设置PIN返回、其他Provider/系统及完整release恢复仍未验收。

## 路径与不变性

新增 `InvalidBackupFlowTest`，仅在debug、空账号origin、宿主明确清空的专用公开夹具环境执行。正常界面先添加既有令牌，用真实MediaStore Downloads发布文件，再通过系统DocumentsUI选取。没有替换备份适配器、密钥、仓库或解密函数，也未改产品代码。

| 输入 | 构造与实际结果 |
|---|---|
| GCM标签篡改 | 正常备份最后一字节翻转；错误提示，不进入恢复预览 |
| 截断 | 正常备份移除末尾7字节；错误提示，不进入恢复预览 |
| 未知信封版本 | 正常备份版本字节改99；错误提示，不进入恢复预览 |
| 已认证的未知文档版本 | 合法编码只将version=1改999，其他键/值全部相同，重新正常加密且独立解密核对；错误提示，不进入恢复预览 |

每项均比较真实vault-state全部文件的名称/密文摘要，并通过Keystore和生产SyncJournalStore读取、完整VaultCodec编码比较恢复前后内容。还验证密码已清空、返回令牌页和既有条目可用。不是只以错误弹框或空列表判定安全。

随后同一流程用合法控制文件真实预览并确认恢复；两条目实际读取，核对新条目密钥/参数，并将原条目和文档元数据完整编码与原基线比较。所有自有Downloads夹具均删除。宿主在instrumentation结束后先正常启动并取得活PID2309，再实际force-stop/启动，PID2361及两条目冷UI恢复通过；新进程未再次逐字段解密，不能把冷UI扩大为独立冷密钥oracle。

## 真实输入与执行

产品debug为 `6c65f9da69078467371d3b6ae9422952407d1e30ed561e77689d902ea0366144`，与此前产品相同。最终测试包为 `dc8026efe089f7777a7f45474cd8ee57906fd4787621ae9f383f7ce1ae88fcee`。没有新增release、产品功能或依赖变更。

两次构建成功，分别3分58秒及2分40秒，使用既有严格依赖门禁、单worker、JDK17。最终API30/host GPU/4核，非root shell UID2000，JUnit1项36.451秒、host flow50.66秒、含启动与清理总122.52秒；当前事件健康通过，自有模拟器及隔离ADB退出，宿主共享设置保持原值。应用锁关闭，无后端/公网SMTP。

130项工程脚本测试通过，包含缺少系统选择器标记、状态不变性、有效控制、清理与版本单独变化证明时拒绝的5项门禁测试。三份workflow通过actionlint，新增backup-invalid CI入口及证据上传；未执行远端CI。未重跑不受本次测试代码影响的App单元测试或完整本地套件。

## 保留失败与审查修正

第一次device-first因误把AVD数据目录当注册目录，预检失败，零instrumentation。纠正环境后旧测试971eaf…的native1项25.855秒完成，但宿主假设instrumentation退出后进程仍存活，pidof失败，整体false。该旧包的未知内部版本输入还缺必填groups，只能证明结构错误拒绝，不能追认为版本门禁已验。

限定独立审查提出IB1（有效控制只比标签）和IB2（未知文档结构先失败）两项测试P2，均修正：完整规范化比较原令牌/元数据，以及从合法文档仅修改版本。新增必需versionOnlyMutationVerified字段，旧弱证明被当前门禁拒绝；最终新包在device-final重新完整执行。初始与修正输入、旧/新APK、原始JUnit、证明及摘要分别保留，不改写失败为通过。独立复核仅覆盖指定源码/证据，不是整个仓库无缺陷证明。

复现：先按 `scripts/dev.ps1` 配置本地工具并构建debug/AndroidTest，再使用专用AVD：

```powershell
python scripts/android_emulator_tests.py --avd xallor_api30_aosp --suite backup-invalid --gpu host --memory 2048 --cores 4 --reset-test-data --output evidence/new-invalid-backup-run
```

需要全新证据目录；仅清空指定debug包，禁止对个人数据设备运行。证据位于 `evidence/invalid-backup-ui-2026-11-12/`，源文件/运行输入/证明均按SHA关联。final-inputs.json是运行前快照，其deviceAccepted=false不是终态；终态以device-final的receipt/summary及results.json为准。公网账号/邮件按用户要求暂缓，无真机，不因此勾选完整T10或目标完成。
