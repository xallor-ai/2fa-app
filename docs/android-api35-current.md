# API35 当前候选诊断

2026-11-12。高版本验收仍未通过。下述两次应用断言正常完成，均被未放宽的系统健康门禁拒绝；不能用它们替代健康 API35、真机或全部兼容性验收。

## 输入与实际条件

使用已在 API30 验证的同一对 R8 临时签名产品8a5237…、独立驱动ba7c26…，未改产品或测试代码。新建专用 `xallor_api35_google_diag`，官方 Google APIs35 revision9/ext13/x86_64、host GPU。实际日志选择Intel Iris Xe/Android Emulator OpenGL ES Translator。请求2048MiB，但模拟器提升到2560MiB，guest实际约2532xxx KiB；不把请求值当实际内存。

avdmanager推导SDK根不正确，新配置中的image.sysdir仅改为实际SDK根下的相对路径，保留原配置。新AVD默认10G数据分区，首次因需12GB而宿主可用约7GB直接退出，未安装应用。请求改2G使初始化能够继续，但模拟器后来重写配置为6442450944字节，不能称实际只有2G；未删除旧设备或历史证据来腾空间。

| 目录 | 真实运行结果 | 是否验收 |
|---|---|---|
| release-first | 2.19秒，磁盘检查退出，零instrumentation | 否 |
| release-disk2g | 224.61秒；2核，JUnit1项及native传递/冷启动断言通过；GMS persistent广播ANR | 否 |
| release-density210-4core | 236.97秒；4核/保留初始化数据；JUnit1项通过；Messaging SIM/Carrier广播ANR | 否 |
| release-actual-density210 | 104.23秒；实际预设硬件密度210、4核；SystemUI KeyguardService ANR，零instrumentation | 否 |

第三轮目录名反映原计划：硬件DPI写入因配置格式被模拟器改写而断言失败，实际该轮没有应用硬件DPI修改，只改变4核和保留初始化数据；不将它冒充DPI因果对照。后续正则草稿有换行风险，未执行；真正按键逐行修改并验证其他键不变的 `config-density210-validated.ini` 才用于最后一次，启动日志确有dpi210。

## 诊断证据与边界

第一轮GMS主线程在配置变化中等待FontsProvider锁，该锁由另一初始化线程持有；guest CPU约98%，CPU pressure some avg10=91.56，memory pressure some=13.82。4核轮当前Messaging ANR的主线程在nativePollOnce，后台线程有初始化锁等待，CPU约95%/74%kernel、CPU pressure83.16；guest memory pressure低不能证明宿主无压力。最后一次当前事件是KeyguardService等待约20秒。不能由这些不同进程/等待栈证明唯一根因，亦不能声称设置密度或核心数修复了历史API35问题。

旧DropBox条目会跨重启保留，不能把其首条当作本轮故障。`results.json`按每轮eventlog列出当前am_anr，原始日志/原始JUnit及native proof都保留。两次native passed=true只描述其中1项应用断言，外层receipt/flow仍为false；没有计为两次成功E2E。四轮自有模拟器/隔离ADB均已退出，测试安装按各轮实际进入阶段清理。

没有禁用Google/SMS/SystemUI包，没有清事件、改变ANR阈值或增加业务等待预算，没有通过小测试或忽略系统ANR来记高版本通过。已停止该环境的进一步重复尝试。需要健康的高版本执行条件继续T04；本机其他可完成工作仍可推进，完整目标不因此宣称完成。公网账号/SMTP按用户要求暂缓，无真机，以上仅公开RFC夹具、本地UI及授权接收。

完整证据：`evidence/api35-current-2026-11-12/`。API30已接受的release结果仍绑定其原设备与输入，不继承为API35通过；见[发布验证](release-validation.md)。
