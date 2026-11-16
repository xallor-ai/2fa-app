# R8 真实晚回复取消与身份隔离

2026-11-16新增[full-03完整扩展回归](release-account-full.md)：同9e/ff0、新f89d驱动在干净API30 AVD一次完成基础＋3恢复＋4产品TLS＋4取消共12业务native，另4环境控制、host集成与全部清理通过。旧7a0的cancel-final-01失败及本页历史专项不改写；本轮26次系统启动均ok，不能倒推旧timeout根因已解决。

本专项继续账号网络计划，使用生产分发、真实SMTP、默认TLS信任、独立UID及普通App界面，不添加产品测试hook、不读产品私有文件。产品仍为9e5e7f…fixture-origin临时签名APK，后端仍为ff0efabe…生产ServerMain分发，产品/服务实现均未修改。范围是API30上的网络回复交付边界，不包括已解码后主线程队列、所有系统/锁/并发组合。

## 本次接受结果（2026-11-16）

工作从11月15日跨午夜继续，原始证据目录保留 `evidence/r8-account-cancel-2026-11-15`。最终接受 `cancel-targeted-01`，仅运行基础注册＋独立云验证＋四个取消场景：5项业务native、4项默认TLS环境控制，退出码0、report.passed=true、cleanupErrors为空。实际独立驱动 `7a0dea4a63c33631aa4abbfc551b9b79b7b1238982d8964066f53aead5a2411f` 严格构建58秒；此前中间重建/原8ba19驱动不作为最终工件。

| 最终业务 | 秒 | 产品 UID、PID |
|---|---:|---|
| 注册/云行/冷账号/密码登录 | 58.599 | 基础流程，应用锁OFF |
| Back取消旧登录 | 20.284 | UID10132，2884→3051 |
| A回复未释放时切入B | 20.671 | UID10133，3262→3470 |
| 同步OFF、本地修改、云列表返回/退出 | 25.490 | UID10134，3634→3839 |
| 应用锁ON的Home/系统PIN | 56.136 | UID10135，4058→4461；正确PIN3、错误1、取消1 |

四项都严格出现ready→armed→held→acted→released；同一份真实上游200/body摘要绑定到释放，未超10秒gate。Back与Home场景proxy写出完成，Switch/Logout场景因App取消socket而写出失败；后两者只证明旧回复释放尝试被取消通道挡住，不称旧明文已被App接收或已解码后回调得到验证。四项都有原生释放ack、后验状态和不同PID检查，A/B实际云密文及完整version保持、PUT上传计数0。

主机与原生邮件分开计数：本轮原生注册1封、host创建B账号1封；独立生产JVM15208→30352、旧/新会话云数据持久化在取消前验证，取消前后两个账号分别独立解密。原测试PIN已清除、原lockScreenDisabled恢复，IME、产品/驱动、reverse、进程树、可见host进程/监听表、隔离ADB、服务秘密/叶密钥和8个SDK摘要后验均通过。

独立host注册终态 `host-enrollment-final` 另有2封实际邮件、两个distinct-seed账号/密文和旧会话跨JVM保持控制；它不增加Android用例数。工程247项中246通过/1符号链接权限skip（60.955秒）；CI接取消标志并actionlint通过，Linux/远端未执行。

原生冻结输入在cancel-final-inputs-01，目录名不代表cancel-final-01失败回归已接受。原生之后仅修正父报告scope的元数据标签、区分baselineAppLock=OFF和optional子场景，未改case/执行/判定逻辑；精确前后SHA和差异在post-native-metadata-source.json。原始rawreport保留旧baseline说明，Home状态以其独立proof为准。新标签有单元测试，不冒充新原生运行。

独立只读终态复核核对102项冻结输入、85项运行输入、8个SDK文件、四个取消proof/严格顺序、邮件计数、PIN及资源终态、元数据差异、247项工程日志和static CI；限定范围未发现剩余明确P0–P2。原文在证据independent-review目录，报告SHA `0e3f20f0…`、checks `26ed7e7e…`。它是字节/现有证据复核，不是独立重跑用例；完整回归timeout和未覆盖范围保持开放。

## 行为与证据规则

AccountScreen在busy时返回调用cancel，关闭当前网络调用并改变generation。应用离开时，仅当应用锁开启才关闭账号/保险库状态；应用锁OFF的Home不应被当作取消。退出账号按产品约定保留本地令牌与同步偏好，验证必须检查保留，而不是要求本地清空。

驱动在自己的case/mode目录写ready，host等待当前proxy请求结束后仅为指定GET路由设置一次性gate，再写armed。真实生产上游200及完整body已收到，才给驱动held。驱动完成指定动作后写acted；host验证严格case/mode/递增序号和同一份route/status/长度/SHA，再release原回复并写released。gate期限10秒，产品网络超时、PIN、系统健康和冷启动门槛不变。

App不携带host测试标记。其回复归属通过每轮空安装、单一原生case、ready前独立请求已完成、登录未绑定身份时的唯一路由或同步OFF云列表来限制；gate只能认领一次，B后续请求不会替代已经held的A回复。host独立oracle不在gate窗口运行。与标记的host-reader控制分开计账，不声称任意并发流量都能靠路由区分。

| 场景 | 释放前实际动作 | 释放后/冷进程检查 |
|---|---|---|
| Back | A的登录钥包回复held；普通返回并确认未登录 | 状态稳定后空首页/未登录，不同PID仍空；随后合法登录与独立OTP成功 |
| Switch | 返回取消A；普通登录B、已同步、首页B令牌/A缺席、独立B OTP，再回B账号页 | A回复释放后B持续保持；不同PID仍只有B数据/正确B OTP |
| Logout OFF | 合法登录A并关同步，普通界面改本地别名；云列表snapshot held后返回并退出账号 | 本地别名/OTP保留，账号未登录、云列表关闭；不同PID保留别名和同步OFF，A/B云密文及版本均不变 |
| Home LOCKED | 系统Settings界面创建PIN，App界面开启应用锁并真实PIN；A登录钥包held后按Home且launcher可见 | 释放后返回仍须系统认证；错误/取消不能显示敏感表面，正确PIN后未登录/空；新PID先被PIN挡住，解锁仍空，随后合法登录可用 |

新B账号通过真实生产email/start、实际SMTP code、register、authorize、encrypted snapshot写入创建，不用替代认证响应。与A的scope、密码、昵称和云条目不同，B使用32字节公开RFC种子，A为20字节；host oracle和独立原生计算分别核对，避免相同OTP掩盖身份混淆。密码学封装经公共golden向量与错误fixturekind/seed控制验证。

每场景前后host独立解密A/B实际云副本，要求密文SHA和完整generation/epoch/revision不变。额外routeRequests按已知路由/方法累计检查PUT snapshot=0，不依赖只保留前256项的诊断事件；260次真实TLS请求回归保护截断后的计数。已取消的登录可能已经在后端产生会话，专项只证明不会恢复本地身份/跨身份写回，不声称撤销已签发服务端会话。

## PIN 与材料收尾

仅专用空凭据模拟器，Home前UiCredentialLease核对原始无凭据/lockScreenDisabled；创建PIN只走真实Settings，认证只走系统PIN界面。清理在本轮产品卸载后核验已知公开测试PIN，才清除并恢复原锁屏设置；未知凭据拒绝清除。任何清理错误使整轮失败，单项失败不跳过其他自有资源收尾。故障测试明确覆盖PIN清理失败后仍关闭独立会话、模拟器、ADB和服务。

桥文件只含case/mode/序号/固定事件；host信号不是发送给产品的指令。敏感输入留在独立驱动临时私有配置，最终卸载清除。证据无密码、邮件code、恢复密钥、明文body、截图或全层级；仅阶段布尔值、PID/UID、回复摘要/计数。宿主注册脚本不保证Python解释器内存已被零化，不当通用秘密管理器。

## 重现与失败分账

按[正式入口](release-account-cli.md)准备精确工件和专用AVD，增加 `--verify-cloud --verify-cancellation`；默认四场景全部执行。`--cancellation-mode`只供显式诊断，单场景通过不写fullCancellationMatrixPassed。完整回归还需显式加恢复、产品TLS和host response-hold标志；各次输入/驱动独立冻结。

`cancel-initial-01` 原8ba19…驱动的四场景执行通过，但switch当时在release后才检查B数据/OTP，且A/B使用相同种子。它是旧断言版本有限结果，不当最终增强身份隔离证据。之后driver7a0dea…已将实际B数据/独立不同seed OTP检查前移到acted前，host强制校验新字段；OTP仅接受实际观察before..after时间片，不接受任意旧counter。1.5秒是采样重试窗口，底层UI查找仍有自身超时，不宣称函数硬总时限。

`cancel-final-01` 的完整扩展回归在邮箱＋密码恢复的冷启动被系统am start -W返回timeout拒绝，WaitTime12934毫秒，已观察新PID3384；尚未执行取消矩阵。事件未记ANR/crash，cleanup为空、SDK不变/host退出后验通过，但根因未证明。该轮保持false/exit1；不得由后续取消专项通过覆盖，也不能把旧驱动完整恢复/TLS验收继承给7a0驱动。

宿主245项完整测试也曾因证书拒绝后自动close丢失fatal alert而失败，原日志保留。测试改用OpenSSL MemoryBIO维持TCP所有权，真实链验证失败后送出其生成的原alert再关闭；不合成alert、不放松信任、不当Android alert证据。
