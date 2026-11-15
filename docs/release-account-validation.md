# 配置R8账号网络：首个真实UI切片

后续正式入口已在Windows/API30 `native-03` 实跑通过：同9e5…产品/267436…驱动/ff0…服务端，1项48.558秒、不同PID2475→2679；四TLS环境控制及全部自有资源收尾通过，最终report/退出码一致。宿主可见进程/OS监听表后验与原SDK摘要已纳入成功条件；Windows Secure System空名通过CIM精确核验，单列系统例外。工程220中219过/1权限skip；独立只读静态复核关闭本轮问题。CI job/actionlint已接，Linux/远端未运行。操作与限制见[正式CLI](release-account-cli.md)。下文保留此前原型检查点的历史结果及当时缺口，不把重复执行算成新业务覆盖。

2026-11-15检查点。仍在执行完整目标；本文不代表整个账号/安全矩阵完成。

## 产物与服务

配置输入 `-PaccountOrigin=https://127.0.0.1:18443`，生产App非debuggable、禁止明文、未嵌入测试CA/自定义TrustManager/HostnameVerifier，实际manifest门禁通过。unsigned SHA256 `addd66a15eed08b647b086a5b59c6ef5d7f349b1556802bb5926d382e42265c8`，临时签名 `9e5e7f302dd452f10c0b78dfaa42b3dac40a9628f44c643c84b61f653f60d1d5`；546个原始payload entries不变，临时私钥删除。不是公开域名配置或正式发布签名，不作为真实令牌唯一载体。

实际运行原ff0efabe…生产分发的 `ServerMainKt`，CIO/SQLite/Angus SMTP，没有改用AndroidAccountHarness或替代认证响应。SMTP仅本机真实协议端点，显式本地明文许可，不宣称STARTTLS或公网投递。独立SMTP接收器验证收件人/用途/序号并只消费一次；桥只向独立驱动自己的临时文件送入真实收到的验证码。

## TLS环境

完整AOSP API30 revision10 x86_64，SwiftShader、4核/2048MiB、540×1200/210dpi。普通只读系统上，产品未安装时用root复制原138个公开系统CA到新建自有目录，加一测试CA并设置对应SELinux类型，临时bind为系统CA视图。随后adb unroot并核UID2000。产品使用平台默认信任；root只用于测试环境引导，不称全生命周期无root或真实锁定手机环境。

四项独立驱动TLS控制通过：安装前根不在默认列表而证书拒绝；安装后正常链/SAN127.0.0.1成功；可信根错误SAN及无关issuer都拒绝。拒绝分支没有HTTP转发/后端请求。普通网络错误不算证书负例。原SDK八个镜像/元文件摘要前后相同，未改原API30/35/36 AVD。此为环境控制，不能替代产品APK证书负例。

早期-writable-system/remount只读写失败、复用用户数据启动超时、disable-verity后重启失败均保留为拒绝。重启失败的launcher退出曾未证明QEMU子进程退出；发现自有PID30028后经命令行/父PID核验单独终止，CIM和5554/5555后验无存活，原镜像摘要再次核验。该旧轮不算通过，纠正记录单列。

## 第一条产品UI结果

`account-ui-connection-close` 的同一9e5…APK通过1个实际native JUnit，28.984秒：

- 用户可见UI关闭应用锁，手工加入公开RFC令牌并独立核OTP。
- 真实获取注册邮件，填写当次验证码/昵称/密码，注册后进入恢复密钥页；默认账号同步ON。
- 实际上传并通过云端副本UI读回issuer/account。
- force-stop后不同App PID2471→2692，账号/令牌及独立OTP仍在。
- UI退出后用密码登录，账号及同步恢复。

独立UID、App非debuggable、未读产品私有文件或使用产品测试hook。恢复密钥可能可见，因此禁止完整层级/截图；诊断只记公开标签布尔值、节点类型数量、已知路由/状态/公开错误码，日志不含密码/验证码/认证头/正文。正常轮产品/驱动卸载、IME恢复、生产进程与私密材料清理通过；launcher字段单独不是子进程退出证明，另做CIM/端口后验。

之前的桥缺失文件合流、文字节点CLICKABLE假设、注册后网络失败均拒绝保留。桥实际对照legacy exec-out返回0且诊断在stdout，而shell-v2退出1且stderr诊断；已用后者。点击改为公开标签的唯一可点击祖先，不放宽业务断言。注册失败对照中start/verify200、grant1/accounts0、UI网络错误、无register转发；代理补齐显式Connection:close后，相同APK/driver/60秒限完整通过。未改产品的一次性请求保护、TLS或超时。

## 保护与边界

宿主TLS真实socket回归覆盖信任/SAN、失败回复计数、空TLS peer、实际后端挂起取消、HTTP1.0关闭及畸形错误观察不改变响应。资源退出用协作读取、worker独占句柄；源审发现过的并发close及清理跳过问题分别有红证据和故障单元控制。生产夹具过滤JVM注入/部署环境，构造失败清已知秘密；实际宿主显式注入无效javaagent/JDK参数后，真实生产服务/SMTP/错误码拒绝/挑战跨JVM重启/一次消费仍通过。单元故障注入不当实际Android验收。

首个UI通过是AppLock OFF的单一切片，不证明新设备清空后恢复、邮箱登录解密、独立客户端解密、分组/冲突/清云/旧身份晚响应或产品证书负例。新9e包的完整本地/锁/独立备份回归尚未重跑，旧e07的六项不继承。现有编排仍是含本机路径的实验脚本，正式可移植CLI/CI和跨平台子进程树清理继续按[计划](superpowers/plans/2026-11-14-r8-account-network.md)实现，不宣称就绪。

最外层收尾后续也改成逐项清理：launcher停止错误不再跳过fixture与SDK审计，错误或必要状态缺失使最终report失败。`account-ui-cleanup-final` 同一流程再次通过1项，38.334秒、App PID2510→2707，内外清理无错误。调用方须核对最终report.passed，不得单凭脚本退出码。两次通过共2个native业务执行，只是1个独特业务切片；两组各4项TLS环境控制另记，不能算8个账号测试。

最终宿主工程197项中196通过/1项因symlink权限跳过（最终47.238秒（此前同计数47.481秒日志另保留）），App debug/release各69、0失败/错误/跳过。sourceFixture的JVM注入、构造部分材料及逐项清理均有单元回归；故障注入控制仍不能证明任意OS子进程路径，旧残留纠正与当前外部进程/端口审计必须一起阅读。当前第一通过的host/driver源码已与后续只影响畸形响应观察的修正分开冻结，最终通过输入另有完整快照。

公网SMTP依用户要求暂缓，无真机，未部署或发布商店。原API35/host GPU问题保持开放。原始证据、精确输入快照和所有失败在 `evidence/r8-account-network-2026-11-14/`；通过前的host/driver输入在 `account-ui-pass-inputs/` 冻结。字节治理见[checkout一致性](checkout-integrity.md)。
