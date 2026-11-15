# R8 同包证书控制与真实响应暂停

2026-11-15，本机 Windows / 完整 AOSP API30 / SwiftShader。最终 `evidence/r8-account-tls-cancel-2026-11-15/tls-final-01` 的 report.passed=true、退出码0、cleanupErrors为空。仍用9e5e7f…产品与ff0efabe…生产分发，两者实现未改、未重建；新独立驱动为 `4c54c07f0f54f1aa7d09b7a15bb3ee3807eaed53a5d7824cf7c35118acf2149e`，严格构建57秒。

## 同一产品的证书负例

产品使用默认平台信任/主机名检查，未加自定义信任或明文入口。基础真实注册/密码登录先证明有效端点；之后每组先重装本轮自有产品，负例与正常重试之间保留同一安装、强停并观察新PID。负例必须显示网络失败、仍未登录/首页空、冷启动仍空；正常重试必须真实登录、同步云令牌、独立OTP与冷账号保持。独立host只在产品窗口以外读取云数据。

| 控制 | 原生耗时 | 产品 UID、PID | 独立窗口观察 |
|---|---:|---|---|
| 可信根、错误SAN | 11.769秒 | UID10135，3888→3989 | ClientHello1、握手完成1、证书alert0、HTTP转发/完整上游回复均0 |
| 同安装恢复有效证书 | 12.680秒 | 同UID，4117→4225 | HTTP转发/完整上游回复各7，实际云OTP与新PID持久化通过 |
| 未知签发者 | 11.813秒 | UID10136，4387→4487 | ClientHello1、握手完成0、SSLV3_ALERT_CERTIFICATE_UNKNOWN1、HTTP两计数均0 |
| 同安装恢复有效证书 | 19.978秒 | 同UID，4617→4753 | HTTP两计数各7，实际云OTP/新PID及独立读云通过 |

每个窗口在证书切换完成后开始，直到自有产品强停和proxy请求结束；先保存观测JSON再校验，排除后续host oracle请求。不能拿最终累计trace中的host告警替代该窗口的产品观测。

主机名错误可能在握手后由OkHttp校验，不能统一要求服务端出现握手证书alert。独立只读复核本机OkHttp Android5.5.1字节码确认先startHandshake再HostnameVerifier.verify；这不是修改产品。fixture分别记录解析ClientHello、握手完成和三种白名单证书alert，不记SNI/异常消息。TLS1.3客户端立即关闭还可能早于服务器完成回调；实socket测试明确区分这些阶段。

受控wrong-SAN负例必须有真实TLS peer观测、零HTTP及UI负例，并要求有效前控和同安装有效后控。ClientHello本身不证明具体客户端异常或证书已验证；最终本轮实际还观察到握手完成1。未知issuer则仍强制要求明确证书alert，只有握手/ClientHello不能通过。普通断网或仅NETWORK文案均不足。

## 真实响应暂停与精确归属

`scripts/response_hold.py` / `TlsFixture.hold_next_response` 在生产后端响应body完整读取之后暂停，最多10秒；gate仅保存状态、长度和SHA256，不存body。释放后原status/body字节原样写出；取消/到期关闭等待中的响应，不伪造认证成功。fixture关闭先cancel再等待workers。proxyWriteCompleted仅证明proxy写完，不能当作App已接受或保证release后还能撤回TCP字节。

最终host集成控制先强停产品、确认无活动请求，再为独立reader绑定随机一次性32hex标记。只有匹配标记的该次GET snapshot可认领gate；无/错标记的同路由响应不会占用它。代理在请求生产服务前剥离 `X-Xallor-Fixture-Request`，不加生产端测试API或产品hook，证据仅记录markerBound=true，不记录标记值。

真实ServerMain已经返回200时，独立客户端仍被阻塞且proxy未写body；release后客户端收到的原始status、长度、body SHA与上游相同，并独立解密核对实际云令牌。worker退出。此为host集成控制，**不是App Home/Back/logout/切账号的取消或晚响应隔离验收**。

## 整轮计数与旧结果

最终8个业务native还包含同新驱动下的基础注册33.116秒、空安装密码21.645、邮箱＋密码23.558、邮箱＋恢复密钥24.149秒；4个默认TLS环境控制另计。3封实际SMTP、生产JVM18876→34252、独立旧/新会话同密文版本与各恢复/正常重试后独立云解密保持。host response hold不算额外native。

工程236项中235通过、1符号链接权限skip（60.944秒）；真实socket覆盖alert、握手边界、暂停/原字节释放、关闭取消及marker选择/剥离。原SDK8文件、自有包/IME/reverse/进程树/可见host监听表/ADB/生产秘密和叶密钥清理通过。没有完整UI dump、截图、明文凭据或运行期数据库进证据。

独立只读终态复核核97项冻结源码、82项运行输入、8 SDK摘要、8业务/4环境与marker hostGate，以及退出/清理一致；限定范围未发现剩余明确P0–P2。报告SHA `3297c416…`、checks `f6ed0513…`；初始字节码发现报告与反汇编文本也保留在证据independent-review目录，不冒充独立重新执行原生测试或全安全认证。

`tls-initial-01` 的旧alert-only门槛把实际wrong-SAN UI拒绝误判失败（native10.921秒），且当时错误证书仍在会造成两个oracle logout清理异常；该轮保留失败/退出1，不计接受。工具现先恢复自有fixture有效证书再清理oracle，相关条件有红绿保护，产品信任未放宽。另一个host测试曾在server握手回调前就关闭TLS1.3 peer，完整229轮失败保留；测试生命周期已修正。

`tls-corrected-01` 首次8业务/4环境通过，但host hold当时未绑定marker，只是该版本的有限结果。最终标记版本独立输入在 `tls-final-inputs-01` 冻结；三个阶段虽同APK/driver，不能把不同host实现互相替代。

## 入口与未完成项

按[CLI条件](release-account-cli.md)，在完整恢复命令上增加 `--verify-product-tls --verify-response-hold`，两者均要求 `--verify-cloud`。CI独立job接入四个扩展标志，actionlint通过；Linux/远端未运行。产品为fixture-origin/临时测试签名，没有公开部署或商店发布。

App晚响应的Back/Home/logout/身份切换、真实系统锁下的相关组合、同步OFF/分组/清云并发、新9e完整本地/锁/备份回归、更高OS与真机等仍开放。公网SMTP按用户要求暂缓，账号注销后续实现，完整Goal继续。
