# R8 账号完整扩展回归（2026-11-16）

`evidence/r8-account-full-2026-11-16/full-03/report.json` 实际 `passed=true`、退出码0、`cleanupErrors=[]`。本轮在同一次运行验证12项业务原生测试和4项独立TLS环境控制；“完整”仅指下列显式扩展矩阵，不是整个产品目标、全部账号行为或所有设备验收完成。

## 输入与环境

| 工件 | SHA-256 |
|---|---|
| 配置fixture origin的R8产品 | `9e5e7f302dd452f10c0b78dfaa42b3dac40a9628f44c643c84b61f653f60d1d5` |
| 独立UID驱动 | `f89d8b54267858f98b8b01f6682f3e70a47219e4ede436f406db213c735790a6` |
| 生产后端分发 | `ff0efabe7090691b7ae019aee6b6774218931cad85a4d2172071c35e5b0d2eb5` |

Windows/JDK17，AOSP30默认x86_64镜像、SwiftShader、540×1200/dpi210、2048MiB/4核。新建 `xallor_tls_full_api30`，关闭硬件键盘和lid；原AVD保留。image.sysdir使用实际SDK绝对路径，原配置草稿保留，运行前配置SHA为 `7acb4ebaab4b2ccdd929d5c11521b12372672e276d1b3dc703816169e8b5d649`。系统CA保留138枚并临时加入1枚；仅产品未安装时root引导，业务ADB UID2000。基础镜像前后摘要不变。

先执行 `. ./scripts/dev.ps1`，再按[正式入口](release-account-cli.md)传入上述核对后的三个工件，使用全新输出目录并增加：

```powershell
--verify-cloud --verify-recovery --verify-product-tls --verify-response-hold --verify-cancellation
```

`--verify-management` 使用独立基线，不能混入此运行；其结果仍是management-12。产品origin为 `https://127.0.0.1:18443`，临时测试签名，不是公开服务配置或正式发布签名。每个脚本输入摘要见 `full-03/inputs.json`。

## 实际结果

| 业务原生用例 | 秒 |
|---|---:|
| 真实SMTP注册、默认同步、冷进程与密码登录 | 42.724 |
| 空安装密码恢复 | 21.258 |
| 空安装邮箱＋密码恢复 | 29.244 |
| 空安装邮箱＋恢复密钥恢复 | 27.599 |
| wrong-SAN拒绝 / 同安装有效证书重试 | 12.257 / 12.720 |
| 未知issuer拒绝 / 同安装有效证书重试 | 10.620 / 12.652 |
| Back取消 | 37.884 |
| 切换B身份 | 29.551 |
| 同步OFF本地编辑后退出 | 25.338 |
| Home应用锁ON / 真实Settings与系统PIN | 58.390 |

12项业务合计320.237秒，不含启动、host集成与清理。另4项环境控制合计1.757秒。全部16份instrumentation各有 `OK (1 test)`。26次记录的系统启动均为 `Status: ok`，没有用到timeout后观察分支；这不证明历史timeout根因已解决。

实际业务SMTP3封，host为B账号注册另1封，分别记账。独立Python/OpenSSL密码认证并解密实际UI上传，生产JVM从41508换为3868，旧/新会话读回相同密文与版本。恢复负例、邮箱身份不能单独解密、不同PID冷OTP均由原生proof核对。

产品两个证书负例均零HTTP转发；wrong-SAN完成握手后拒绝主机名，未知issuer有明确证书alert。两次有效重试各7次请求/回复，保持安装UID。host response-hold有精确请求marker，核对真实上游200、原字节摘要与独立云解密；它不是App取消回调证明。

四个取消gate都完成ready→armed→held→acted→released，未超过原10秒期限。B不同种子数据/独立OTP在释放A回复前核对，冷进程保持B-only。退出保持本地alias、OTP和syncOFF。Home真实PIN正确3次、错误1次、取消1次，冷启动未认证不可读。四窗口A/B云密文和版本不变、零PUT。

App取消gate没有产品请求marker，使用单case/路由/无自动同步的隔离窗口；switch/logout的旧socket写失败，不代表App消费、解码或排队执行了迟到body。更多操作/已排队回调/并发/系统锁与OS组合仍未覆盖。

产品/driver卸载、PIN移除、锁屏与IME恢复、reverse移除、自有模拟器/隔离ADB/后端停止、秘密和叶私钥删除、SDK及宿主退出后验均通过。原始report SHA为 `6fd77e306d48fc055f5198665eb04237da4b80542025ad3fa4c9d2972098d86b`；逐项复核见 `audit-full-03.json`。

## 失败与审查

`full-01` 在粗粒度 `adb-environment-start` 阶段拒绝、零业务。独立启动诊断实际发现旧AVD内已安装driver；修正阶段标识后该拒绝归为 `driver-preflight`，仍不接管或卸载已有安装。原报告不足以反向证明该轮唯一根因，不能重写为通过。新增回归先失败后通过，验证拒绝发生在所有权认领/安装前。

`full-02` 在后端启动前置失败，原生日志为JDK UnixDomainSockets `Invalid argument: connect`；继承的TEMP/TMP是8.3别名。`full-03`使用现有dev.ps1正常临时目录，未修改产品/网络超时。两次失败原report均保留为false，清理均无错误。

旧 `cancel-final-01` 冷启动timeout及其7a0驱动范围保持原样；当前f89d完整矩阵是新结果，不继承或覆盖它。258项工程脚本257通过、1项宿主符号链接权限跳过（63.763秒）；仓库和workflow静态门禁通过，远端CI未执行。独立只读复核核对原始日志、摘要、PIN/清理和取消gate边界，无阻断发现；不是全仓安全认证或另一轮设备执行。

公网SMTP按用户要求暂缓，真机/物理相机/生物识别、健康高版本矩阵、正式签名和公开部署仍未完成。账号注销按用户决定列后续功能，不新增首版入口。

本轮独立交付位于 `deliverables/2026-11-16-r8-full/`，源码提交、文件长度与SHA-256以该目录 `MANIFEST.json` 为准。它包含当前源码、原固定产品/driver/后端和本轮脱离runtime的证据归档；源码归档未在新目录重建，不借用旧独立构建冒充本轮验收。历史交付目录及其manifest保持冻结。
