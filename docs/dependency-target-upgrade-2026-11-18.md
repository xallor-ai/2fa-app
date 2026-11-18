# 依赖与目标平台升级（2026-11-18）

本轮继续实际修正前轮保留的14条lint提示，替代“接受旧固定版本”的当前维护决定。旧交付及历史测试结果不变；新依赖和target37必须使用新APK重新验收。

## 候选版本与来源

| 组件 | 原版本 | 本轮候选 |
|---|---|---|
| Compose BOM（运行及instrumentation） | 2025.10.01 | 2026.09.00 |
| Activity Compose | 1.11.0 | 1.13.0 |
| Lifecycle三组件 | 2.9.4 | 2.11.0 |
| CameraX三组件 | 1.5.3 | 1.6.2 |
| ZXing（应用及独立驱动） | 3.5.3 | 3.5.4 |
| UIAutomator（两套驱动） | 2.3.0 | 2.4.1 |
| Jupiter / Platform launcher（全项目） | 5.11.4 / 1.11.4 | 6.1.3 / 6.1.3 |
| target SDK（应用及独立驱动） | 36 | 37 |

候选由官方Google Maven/Maven Central元数据核实；原始XML与摘要保存在`evidence/local/dependency-upgrade-2026-11-18/upstream/`。Compose BOM实际将部分运行组件升级到1.12.1；Material3 1.4.0及icons 1.7.8由该BOM决定，不人为统一为相同数字。

预检实际AAR的最高要求为compileSdk37.0、AGP9.1.0，实际类元数据最高Kotlin2.1、字节码最高Java11；本项目现有compileSdk37.0/AGP9.1.1/Kotlin2.2.21/JDK17足以进入严格编译验证。兼容性预检不代替编译、R8和运行验证，也不因发布说明文字不同就额外升级工具链。

## 供应链及许可

两套profile锁分别生成候选；普通复验无锁或校验写入参数。不删除旧校验摘要、不添加宽泛忽略规则。运行清单必须覆盖两套实际inventory并集，每个新制品核实际SHA、POM及许可。

Camera core 1.6.2仍静态链接libyuv；额外BSD全文与原固定文本一致，保留Apache与BSD两项。ZXing 3.5.4的Apache许可由该版本父POM确认。新增Guava系列仅按已审查精确坐标接受继承许可；checker-qual 3.43.0保留实际JAR内MIT全文，不能误归为Apache。未知坐标、额外许可及变化文本继续拒绝。具体来源与审查边界见本轮`phase3-license-review.json`及传递依赖审查。

## target37网络边界

Android17对target37添加隐式localhost明文例外，单靠`usesCleartextTraffic=false`不足以维持发布包旧边界。release使用独立NSC：base禁止明文，显式localhost域也禁止明文。明确一个loopback域会阻止平台再生成隐式loopback配置；其余域和IP继承base。信任根、证书透明度和ECH仍采用平台默认值，未放宽证书验证。

debug仍只允许字面127.0.0.1供专用模拟器adb reverse使用，其已有显式loopback配置同样抑制隐式例外。真实instrumentation分别读取安装包所选OkHttp平台和系统策略，核对外部域、localhost变体、loopback地址；报告实际API、build和target。此测试不发送网络请求，不证明TLS握手。

发布包门禁验证真正Android namespace和系统属性ID、manifest引用的NSC资源ID、资源表中的唯一default文件，以及该实际二进制XML的精确策略。拒绝alias、限定资源、调试/用户CA配置和其他未经审查的覆盖；不能仅凭同名XML文件存在通过。

平台依据：[Android17行为变化](https://developer.android.com/about/versions/17/behavior-changes-17)、[网络安全配置](https://developer.android.com/privacy-and-security/security-config)。固定framework源码与修正的预检推断保存在`target37-implementation-addendum.json`；debug必然改变的初始推断已被源码核查撤回，未删改原记录。

## 验证进度

第一组升级后的strict复验：14个JVM模块387项、App Debug/Release各104项通过，无失败/错误/跳过；独立驱动编译通过；lint每变体14→10。该阶段结果不替代之后UI组件和target37候选的验证。

启用扩展候选的strict构建23m01成功：App双变体各104项（0失败/错误/跳过，XML晚于本次命令开始），Debug/Release lint均0错误0警告，原14条全部消除；Debug、androidTest、独立驱动及R8 Release均成功。实际Release APK的namespace/系统属性ID、类型、SDK、资源绑定及精确NSC检查通过；发布包110个外部组件加2项素材、12份许可全文，以及server26组件/14正文/对应邮件库源码归档均核对通过。

移除扩展首次strict因AGP任务执行时才登记的空`androidApis`缺锁而拒绝。通过实际资源任务补采集后，全部组件行及verification原始字节不变；无宽松锁或手写假配置。strict重跑12m59成功，104项单测、R8和Debug lint0通过，实际DEX确认不含可选实现。原失败与前后摘要见`late-config-review.json`，维护命令已同步到[依赖门禁说明](dependency-integrity.md)。

Compose1.12.1同时将旧测试工厂标为弃用，首次新构建记录43条编译提示。工厂迁移本身仅将40个文件的import改为`junit4.v2`；采用新版StandardTestDispatcher，没有强制旧调度器或屏蔽弃用。独立精确源码核对确认JUnit rule两条构造链的原总超时/context/clock相同，只有组合协程调度不同。此阶段之后的边界适配另记如下，不能把所有改动概括成“只有import”。`waitForIdle`不能当I/O或host屏障，预检记录见`compose-v2-review.json`。

精确APK检查复用时同时修正两项原有P2：外部namespace/自有属性ID可冒名系统安全属性，以及首个`uses-sdk`掩盖后续覆盖。实际binary parser对所有消费的安全/身份属性校验Android绑定和SDK固定ID、布尔/整数/引用原始类型，并要求唯一SDK声明。39项聚焦测试通过；独立28项及额外140项属性负例复核两项闭合。全量Python曾在并发Gradle重负载时出现两个子进程启动超时，该失败和ResourceWarning记录保留，未放宽期限，不当最终全量通过。

API30/API37已完成下面列出的新包定向验证；最终主机门禁另见收口结果，不继承旧包完整历史矩阵。CI新增独立API37网络/本地/精简发布流程，actionlint及前置依赖检查通过，远端未执行。

## 兼容性修复及分阶段证据（续至11-19）

- Foundation1.12.1的点击包装先读取附着节点的声音配置，再执行业务回调；删除或锁定后重放已分离节点会先被框架拒绝。首轮API30离线17项中1项因此失败，系统/清理通过，原记录保留。三份测试改为明确分层：保留附着UI的跨周期复制正例；对相同令牌ID验证实际ViewModel入口的正常、删除拒绝、撤销恢复，以及原锁定/期限/密钥关闭/密文/冷恢复断言。没有生产钩子或异常吞掉。到期无操作的`done`表示完成，可更新journal修订号，不能误当“授权恢复”或强加密文逐字节不变。
- 新证据版本拒绝复用旧分离UI回调证明；主机用独立Python HMAC核对公开RFC种子的实际复制时间窗。API30关闭扩展、完全离线的17项主流程加1项隐私检查及冷恢复已通过（345.16秒），IME/网络设置和所有自有进程/ADB收尾通过。它是该阶段的精确APK结果，不自动扩展为后续所有测试库版本或全部平台通过。
- API37实际平台测试已通过：API37/Android17/REL、target37、实际安装包加载`Android10Platform`，9个主机名/IP与系统策略一致；全局明文关闭，debug只允许字面127.0.0.1。没有发送HTTP请求，不当TLS握手或发布包网络运行证明。
- API37首轮UI17项中7项被旧Espresso3.5.0的`InputManager.getInstance`反射初始化阻断。显式测试依赖改为官方稳定Espresso3.7.0，其API>=23使用公共Context服务。只增加4个AAR/POM摘要，旧1366项不变；两套锁的Espresso条目均只在AndroidTest配置；disabled完整差分已核，enabled缺少完整升级前快照，不声称全量字节差分。运行inventory及catalog不变，严格编译和双lint0复验通过。具体证据见`espresso-api37-review.json`及独立审查，不用alpha或降低目标SDK。
- 其后4项因真实IME可见前置条件不满足而拒绝；相同APK受控设置0→1后这四处均通过，实际保存时IME450px、视口稳定253ms、单次保存，结束后原0恢复。AVD配置`hw.keyboard=no`，不能据设置名臆断物理键盘存在。CI三条settled本地命令显式使用已有可恢复IME lease，并增加前置检查先红后绿。
- 最后一项参数选择超时只证明未等到弹窗，失败后截图不足反推触点。单独诊断实测焦点弹窗会令IME397→0→397，观察本身引入调度边，因此诊断1项通过加冷参数1项不当修复。正常路径移除重型观察，将真实主窗口焦点、弹层退出、按实际编辑状态恢复IME及连续250ms稳定视口，合入原有最后五秒完成预算；保留原三处五秒等待、标准单击、无重试/隐藏键盘/额外预算。无观察版完成等待实际通过；随后对首次保存和四次备份首页导航增加共用的五秒点击前提，真实窗口/IME/可触点连续稳定250ms后仅滚动至多一次、点击一次，旧页面20秒等待和业务期限保留。最终API37完整17+1项、冷恢复和清理通过。

公网账号/SMTP、真机、生物识别、物理相机和商店发布仍遵从用户之前确定的验收边界，不把模拟器通过扩展为这些场景通过。


## 新候选已通过的实际验证

| 范围 | 结果与边界 |
|---|---|
| JVM/构建 | 14个JVM模块387项、App双变体各104项，无失败/错误/跳过；所有覆盖率和编译测试发现检查通过。原始完整运行与后续缓存复用分别记账。 |
| Lint/依赖 | Debug/Release原14提示全部清零；两套严格锁、1370个摘要与137个运行组件清单核对，运行inventory在Espresso测试升级前后原字节相同。 |
| 本地与平台 | API30移除扩展完全离线18项、API37默认配置完全离线18项通过，含隐私及冷启动；API37实际HTTP平台9目标策略1项通过，不发送请求。 |
| 锁定/恢复 | API30原十秒应用锁/撤销与窗口返回各2项（含新进程），备份恢复legacy选择器真实before/after强杀各通过；预期中断不当成功JUnit，不继承全选择器/云24矩阵。 |
| 账号 | API37真实CIO/SQLite自动同步1项加生命周期边界3项通过，不当两个Android设备或公网SMTP验收。 |
| 布局 | API37高度480dp的360/390/412宽度×明暗×1/2倍字号12组合通过，真实图像/二维码/几何及原配置恢复通过；不是TalkBack人工验收。 |
| R8 | 同一unsigned77ce262c…/临时测试签名bf92fa34…：API37实际UI独立OTP、URI/PNG跨UID、冷启动通过；应用锁4次合法/1次错误/2次取消及三PID通过；保护备份9次认证、实际SAF与独立OpenSSL/scrypt/AES-GCM解密、错误/取消/重复/冷恢复通过。生产私有文件/调试hook未读用，非正式签名。 |

所有新native通过都要求系统健康与自有AVD/私有ADB/后台及凭据/设置清理成功。各阶段绑定自己的APK/driver SHA，不把旧测试库、移除扩展、诊断观察或特定OS结果互相继承。

数字凭据兼容层只在独立驱动内，保留旧输入框与已观察SystemUI数字面板两分支，严格限定系统容器/App标识/标题/唯一按键，使用真实UI认证。初始设备准备只在本轮新建PIN成功、真实所有权后首次启动前执行；不改后续App PIN/取消/冷启动行为。设备PIN计数与App认证计数分离。取消记录同时声称消失与仍可见的纯证明漏洞已由负例修正；用新验证器重新接受上述实际记录。


## R8凭据界面与最终边界

API37基础R8先因客体QWERTY已连接、硬件IME偏好0导致未实际显示键盘而拒绝。使用已有可恢复IME lease后，真实键盘出现/关闭、独立OTP/URI/PNG/冷启动通过，旧偏好恢复。受保护流程原初始失败停在SystemUI锁屏，未到App设置：新增仅在本轮成功建立PIN且真实所有权后、初次App启动前执行的20秒设备前提，通过公共Power/Keyguard API和必要的真实SystemUI PIN完成准备，绝不修改全局start或后续App PIN/取消/冷启动；该次通过实际无需额外设备PIN，不能假称重现了旧休眠原因。

实际App认证又识别到Android17系统数字面板已不再暴露旧EditText。独立驱动现保留旧模式，并对新模式严格绑定SystemUI compose凭据容器、Xallor标识、两种允许标题、唯一数字和Enter/Cancel，逐次在容器内点击可点击祖先；不存在输入框或不完整面板不会被当作认证消失。API37数字模式的4次合法/1次错误/2次取消及9次备份认证均实跑；API30旧模式4/1/2亦通过。主机新进程用修正后的冲突布尔字段拒绝器重新接受三份真实回执，所有PIN/IME/安装/进程/ADB收尾通过。临时设备PIN与App认证次数分开，不读取生产私有文件，不新增产品测试开关。

原始失败、诊断观察、源版本绑定与新通过保存在`evidence/local/dependency-upgrade-2026-11-18/`，目录沿用启动日期，运行跨至11-19。精确分阶段结果和完整原始失败不互相覆盖。公网域名/SMTP仍按用户要求暂缓，真机/生物识别/物理相机/TalkBack/远端CI与正式签名发布仍未验收；延期平台不是本次维护实现项。


## 收口

最终空闲宿主Python全量353项（352通过，1项Windows宿主symlink权限跳过）；修订后的取消冲突证明重新接受实际原生记录。最终strict Gradle收口1m50成功，App双变体单测/双lint/独立驱动通过，其中已有输出按日志复用，不冒充全部重新执行。两变体lint均0错误0警告；没有全局lint/编译警告抑制、宽泛dontwarn、降级SDK或业务重试。

独立源码、供应链和原始回执审查未发现本范围未闭合P0–P2。源码ZIP另存于`deliverables/2026-11-19-dependency-upgrade/xallor-source.zip`及同目录维护清单。该包只含源码/设计引用及内嵌逐文件SHA清单，按规则排除SDK、缓存、构建、运行数据、已知凭据文件类型及历史证据，未执行通用秘密扫描；本轮为工作树增量构建，**未对新ZIP执行独立解压重建**。构建起点为e6196fc上的未提交升级，最终归档提交另由维护清单标识，不把旧R8内Git元数据当作新提交构建证明。旧两份冻结交付保持原SHA。

原生回执按阶段APK精确绑定：较早network使用dbf5测试APK、基础R8使用d12驱动，后续数字/旧式凭据R8使用237d驱动；测试源随后仅增加无业务变化的驱动适配，不声称所有较早场景重新针对最后driver运行。新目标平台完整原历史矩阵、真机、物理生物识别/相机、TalkBack、公网/SMTP和发布仍属已明确的外部或延期范围。
