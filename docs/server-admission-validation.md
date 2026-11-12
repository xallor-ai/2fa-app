# 本地真实服务并发准入验证

2026-11-12。补T06中的单实例、本地短突发与SMTP容量路径，使用安装分发包lib内的生产ServerMain独立JVM、真实CIO/SQLite/Angus和loopback SMTP。没有替换密码哈希、存储或MailSender，也未访问用户的公网账号/SMTP环境。不代表公网容量、代理拓扑、持续压测或完整安全复核。

## 实测与断言

| 场景 | 最终真实结果 | 保留边界 |
|---|---|---|
| 48个并发密码任务 | 同一邮箱预算10；38次429/rate_limited、2次401/invalid_credentials、8次503/busy。A已有会话可读，B可另行登录且即使查询参数指定A仍只得到自己的密钥包 | 3195ms为此有限流程观测，不是生产吞吐SLO，也没有独立测量KDF最大同时执行数 |
| 密码预算跨进程 | SQLite中原邮箱counter=10；PID40436→36364，新进程在原60秒窗口内仍429，原A会话可用 | 计时同时要求now≥started且<started+60000，不以时钟回退解释429 |
| 128个并发健康任务 | 119次200、9次429；ready已占1，实际IP预算与SQLite counter均120；重启后原窗口仍429 | 公共health也受HTTP准入，预算耗尽时429符合当前策略，不说health在任何压力下总200 |
| SMTP容量 | 两条真实SMTP DATA到达并挂起回复，第三次503且未创建第三条TCP连接；占用期间health200，174ms内释放，两实际邮件码可验证，随后新发送成功 | 只控制测试SMTP对端回复；生产5秒超时未改，测试要求4500ms前释放。不是外网送达/STARTTLS验收 |

所有429检查稳定错误码、no-store和正数Retry-After；非限流密码结果仅允许invalid_credentials或busy，不把数据库unavailable等异常吞成正常拒绝。SMTP满额产生的第三挑战实际delivered=0且已consumed，不能作为已送达码；释放后验证的两条MIME邮件来自真实传输。

`DistributionServerProcess`抽取原运维过程测试的启动/输出/终止逻辑，默认仍以HTTP读库health确认ready；仅在专门验证已耗尽HTTP预算时，以生产ready日志发现端口，并立即要求真实health返回429。没有跳过预期结果。它大小写不敏感地清除继承的XALLOR与JVM注入配置，再设置明确的临时数据库、公开秘密、loopback收件器和发件地址；不是整个宿主环境沙箱，不声称隔离所有环境变量。自有主服务/输出reader、请求executor和SMTP接收器按finally/use清理，不泛称任意故障都保证回收。

## 实际执行版本

首轮新增3项34.421秒、目标构建4分5秒通过，输入/XML/测量另存targeted-inputs。随后补Windows环境名大小写与重启时钟下界，最终完整server:test为15类43项、0失败/错误/跳过，构建9分31秒；最终新增3项54.785秒，所有旧40项（含抽取启动器的运维案例）同时回归。没有以首轮结果替代补强源码。

执行用28个lib运行JAR；分发包另有1个对应源JAR位于third-party/legal/sources，共29个JAR全部与原ed81af…包逐字节相同。最初将旧ZIP全部29与仅lib的28比较，错误报告sources.jar缺失；纠正版按相对路径对齐，确认没有删除/新增/变化。初始比较保留但不得当依赖漂移证据。原始JUnit、最终源与运行JAR摘要、测量及限定独立核对见 `evidence/server-admission-2026-11-12/`。

静态模块/源码边界检查通过，不是秘密扫描或功能验收。既有CI的server check自动包含新案例，未实际执行远端CI；本阶段未修改workflow，未重复旧Python/App/设备/完整核心覆盖率测试，未生成新的生产JAR/APK。

## 范围治理与后续

用户明确确认账号注销暂不加入第一版，当前产品规范升v0.38，架构表将其标为未实现的后续功能；退出登录、清云、本地令牌保留继续各自独立，不新增注销入口/接口。它不再被误列为第一版应完成但实际缺失的能力。

尚待公网TLS/SMTP与真实投递、反向代理后的来源IP策略、多IP/长稳/更大负载、KDF峰值资源测量与完整安全复核；本阶段仅关闭上述本地短突发子项，T06与完整目标未完成。

host GPU下R8 native crash仍P2未解。官方记录37.2.13修复一项OpenGL资源泄漏，本机该版本已安装；该说明不是本次glPixelStorei/Skia崩溃的修复证据。Android11候选源中swapBuffers帧入口有GL_CHECKPOINT，宏对已有GL错误直接fatal，故栈指向该点不独立证明错误由swapBuffers本身生成；候选代码尚未与安装系统二进制Build ID映射，精确gfxstream候选URL读取也未成功。没有新模拟器执行或根因关闭。研究材料与Apache许可在本阶段graphics-source；参考[官方版本说明](https://developer.android.com/studio/releases/emulator)、[AOSP候选pipeline](https://android.googlesource.com/platform/frameworks/base/+/android-11.0.0_r48/libs/hwui/pipeline/skia/SkiaOpenGLPipeline.cpp)、[GL检查宏](https://android.googlesource.com/platform/frameworks/base/+/android-11.0.0_r48/libs/hwui/utils/GLUtils.h)。
