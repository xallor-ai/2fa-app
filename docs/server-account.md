# 账号服务：运行与协议

2026-11-12运维补充：分发包新增ops/server-backup.py，支持受控集合锁、备份完成清单/摘要核验和显式保留。实际生产JVM在线同步库备份/恢复及v1结构夹具迁移已在本地通过；当前 fresh `:server:test` 为 51 项零失败，OS调度器安装、加密介质/秘密独立备份、真实旧版本回滚与公网部署仍待。使用与精确范围见[运维说明](server-operations.md)。

本模块实现 Ktor HTTP、SQLite 持久化和 Angus SMTP 邮件发送。Android 登录、云密文同步与清云已接通并有真实后端证据；双Android交替冷启动的恢复/修改/删除已有API30设备记录，同时在线与更多系统组合仍待验，见`android-two-device.md`。会话退出已实现；用户于2026-11-12明确账号注销暂不加入第一版，删除服务端账号属于未实现的后续功能。这里的服务不是HTML原型的模拟账号。

## 构建与本机启动

需要 JDK 17。Windows 在项目根目录执行：

```powershell
. ./scripts/dev.ps1
./gradlew.bat -PcoreOnly check jacocoTestReport :server:installDist :server:distZip
```

安装目录为 `server/build/install/server/`；Windows 入口为 `bin/server.bat`，Linux 为 `bin/server`。分发包包含运行 JAR 和依赖，需要另行安装 JDK 17；不包含数据库、服务端秘密或 SMTP 凭据。

首次运行在仅服务账号可读的持久目录准备 **32 字节密码学随机二进制文件**，设置 `XALLOR_SERVER_SECRET_FILE`。文件不是口令或 64 字符十六进制文本。不要重复生成后覆盖现有文件：数据库保存其校验指纹，错配拒绝启动；它用于验证码 HMAC、限流桶和未知账号参数派生。备份此文件，使用操作系统 ACL/权限保护，不能提交 Git。

PowerShell 示例仅适用于事先设置好 ACL 的专用目录，CreateNew 拒绝覆盖：

```powershell
$xallorKeyPath = Join-Path $PWD 'runtime/server.secret'
[System.IO.Directory]::CreateDirectory((Split-Path $xallorKeyPath)) | Out-Null
$xallorKeyBytes = [byte[]]::new(32)
[System.Security.Cryptography.RandomNumberGenerator]::Fill($xallorKeyBytes)
$xallorKeyStream = [System.IO.File]::Open($xallorKeyPath, [System.IO.FileMode]::CreateNew)
try { $xallorKeyStream.Write($xallorKeyBytes, 0, 32) }
finally { $xallorKeyStream.Dispose(); [Array]::Clear($xallorKeyBytes, 0, 32) }
$env:XALLOR_SERVER_SECRET_FILE = $xallorKeyPath
$env:XALLOR_DATABASE = Join-Path $PWD 'runtime/xallor.db'
$env:XALLOR_SMTP_HOST = 'your-smtp-host'
$env:XALLOR_SMTP_PORT = '587'
# SMTP 用户与密码通过服务管理器/秘密注入设置，不把真实值写入版本库或示例。
& ./server/build/install/server/bin/server.bat
```

| 环境变量 | 默认 / 规则 |
|---|---|
| `XALLOR_DATABASE` | `runtime/xallor.db`，持久本地磁盘，单实例 |
| `XALLOR_SERVER_SECRET_FILE` | 必填，恰好 32 字节 |
| `XALLOR_BIND` / `XALLOR_PORT` | `127.0.0.1` / `8787`；测试可用端口 0 |
| `XALLOR_TRUST_TLS_PROXY` | `false`；非回环绑定必须显式设置 `true`，仅供可信 TLS 反向代理内网 |
| `XALLOR_CLIENT_IP_PROXIES` | 默认空；最多32个逗号分隔的精确IPv4/IPv6字面量，非空必须同时显式声明TLS代理。仅这些TCP对端可提供单个 `X-Real-IP`，不接受CIDR/主机名/zone/端口或多跳链 |
| `XALLOR_SMTP_HOST` / `XALLOR_SMTP_PORT` | 主机必填，端口默认 587 |
| `XALLOR_SMTP_FROM` | `support@xallor.com`；部署方必须有该发件域授权 |
| `XALLOR_SMTP_USER` / `XALLOR_SMTP_PASSWORD` | 可同时省略，配置时必须成对；真实服务通常需要 |
| `XALLOR_SMTP_STARTTLS` | `true`，要求 STARTTLS 与服务器证书身份校验 |
| `XALLOR_ALLOW_LOCAL_SMTP` | `false`；只有显式开启且 SMTP 主机为回环地址，才允许关闭 STARTTLS |

所有布尔配置只接受 `true` 或 `false`。服务端没有自动配置 TLS 的能力，代理标志只是部署前提声明，不能把明文监听变成 HTTPS。公开部署前必须配置 TLS、限制后端网络访问、请求体/连接/超时限制，关闭代理正文与 Authorization 日志。此阶段未执行公开部署。

`GET /health` 实际读 SQLite，成功返回 `{"ok":true}`。它不承诺 SMTP 可达。服务不会打印验证码、邮箱、认证材料或请求正文；错误响应只含稳定错误码。框架启动信息会包含监听地址。

## API v1

JSON 必须严格 UTF-8，单个请求体最多 16 KiB，读取最多 10 秒，拒绝未知字段。鉴权使用 `Authorization: Bearer <accessToken>`。成功返回 HTTP 200；正文 DTO 以 `protocol/AuthProtocol.kt` 为准，时间均为 Unix 毫秒。错误为 `{"error":"..."}`，不回显输入。

| 方法 / 路径 | 输入 → 行为 |
|---|---|
| POST `/v1/auth/email/start` | `email,purpose=REGISTER/LOGIN` → challengeId、过期时间；真实发送邮件 |
| POST `/v1/auth/email/verify` | challengeId、六位 code → 注册 grant/scope 或登录 session |
| POST `/v1/auth/register` | grant、nickname、bundle、authentication、managementProof → 创建账号与会话 |
| POST `/v1/auth/parameters` | email → scope 与固定密码 KDF profile/salt |
| POST `/v1/auth/password` | email、authentication → session；不上传原密码 |
| POST `/v1/auth/refresh` | refreshToken → 新 access/refresh；旧 refresh 立即失效 |
| POST `/v1/auth/logout` | Bearer → 撤销当前会话族 |
| GET `/v1/account` | Bearer → scope、邮箱、昵称、密钥包修订号 |
| PATCH `/v1/account/nickname` | Bearer、nickname → 更新后的账号 |
| GET `/v1/account/keys` | Bearer → revision、加密密钥包 |
| POST `/v1/account/password` | Bearer、expectedRevision、bundle、authentication、managementProof → 原子改密码并发放新会话 |

401 表示凭据无效/过期；403 `reauthentication_required` 要重新登录；409 表示账号已存在或修订冲突；429 限流；503 暂不可用。邮箱尚未验证时，发码行为不根据账号存在与否分流；只有验证了邮箱所有权之后才返回 `account_exists` 或 `account_not_found`。

邮箱身份规范：去首尾空白、大小写不敏感、域名 IDNA；只接受 ASCII local-part，不支持 SMTPUTF8 本地部分，不应用 Gmail 点号/加号折叠。昵称支持 Unicode，1–64 UTF-16 单元，拒绝控制字符和不成对代理项。

## 身份、密钥与并发

- 客户端根钥、恢复码、解包密码均不上传。服务端收到用途隔离后的认证材料，存随机盐 Argon2id verifier（19 MiB、2 次、并行 1）；管理证明和随机会话 token 只存 SHA-256。密钥包装原样保存为密文。邮箱和昵称属于服务端可见资料。
- 邮箱码有效 5 分钟、最多 5 次失败；同邮箱同用途新码使旧码失效。注册 grant 有效 10 分钟且一次性。失败次数、消费及注册原子状态存 SQLite，重启不能重置次数。
- access 有效 15 分钟；会话族绝对有效期 30 天，不因 refresh 延长。每账号最多 20 个族，每族最多 1024 个 refresh 记录。刷新采用轮换；旧 refresh 重放会撤销整个族，包括并发获胜的一方。客户端必须串行刷新，响应丢失后重新登录，不能盲目重试旧 refresh。
- 密码变更要求登录不超过 10 分钟、根钥管理证明、当前 revision；保留根钥及恢复包装，只换密码包装和登录 verifier。事务同时更新密钥包、推进 authVersion、撤销全部旧会话并创建新会话；任一步失败回滚。邮箱会话单独没有管理证明，不能重置旧库密码。
- 登录 KDF 在事务外执行，提交会话时重新核对 authVersion；注册与改密 KDF 后也重新验证 grant/修订。慢计算不占 SQLite 写锁，也不能越过并发改密撤销。
- SQLite 使用 WAL、FULL synchronous、foreign_keys 与 BEGIN IMMEDIATE。不是分布式数据库，不支持多节点共享网络文件系统；事务回滚及进程终止后重开测试不等于硬件掉电验证。
- 未知邮箱参数由服务端秘密确定性派生，格式与已知用户一致；错误登录执行同类 KDF。仍不承诺严格恒定网络时延或防止攻击者通过历史参数变更推断状态。

限额：HTTP 全局 600/分钟、每源 IP 120/分钟；发码同邮箱 5/15 分钟、IP 20/15 分钟、全局 60/分钟；密码尝试同邮箱 10/分钟、IP 30/分钟；参数与刷新各 IP 60/分钟。桶持久化并在回退时钟时拒绝请求。SMTP 和服务端 KDF 各最多 2 个并发工作。当前不信任转发 IP 头，代理后的所有请求会共享代理 IP 配额，部署需按可信拓扑继续完善，不能随意启用任意 X-Forwarded-For。

SMTP 不使用数据库 outbox：若邮件成功发送但进程在标记 delivered 前终止，该码不能使用，用户可重新获取。邮件接受不代表最终投递到真实收件箱；本地 SMTP 测试不替代 SPF/DKIM/DMARC 与真实投递验收。

## 存储与运维边界

数据库包含个人资料、密码 verifier、加密包、会话哈希和限流状态，必须保护整个目录及 WAL/SHM。不要在服务运行中只拷贝 `.db` 忽略 WAL。分发入口提供本地运维命令，不暴露 HTTP 管理接口：

```powershell
# 两个目标文件都必须不存在，父目录必须已经存在且受到权限保护。
& ./server/build/install/server/bin/server.bat --backup runtime/xallor.db runtime/account-backup.db runtime/server.secret
& ./server/build/install/server/bin/server.bat --restore runtime/account-backup.db runtime/restored.db runtime/server.secret
```

备份使用 SQLite `VACUUM INTO`，包括已提交 WAL 内容，校验 schema、完整性、外键和秘密指纹。先写同目录临时文件，校验并刷新磁盘后移动至目标，不覆盖已有目标；异常时不把部分文件标记为成功。进程被强制杀死可能遗留 `.xallor-snapshot-*` 临时文件，不能作为已成功备份使用。SQLite 的一致性说明见[官方 VACUUM INTO 文档](https://www.sqlite.org/lang_vacuum.html)。

恢复也只输出新文件，**不会覆盖正在使用的数据库、切换配置或重启服务**。它清除所有登录会话、邮件验证码和注册 grant，并随机失效化旧密码 verifier，避免恢复已经注销的会话或已被安全重置的旧密码。所有用户须先用邮箱验证码登录，再用原包装对应的密码或恢复码解开根钥并设置新密码。邮箱验证仍不能解密数据。恢复不会改动原备份、源数据库或根钥包装；无法从历史备份恢复其创建之后才存在的数据/密钥。

操作流程：在线生成备份，秘密文件另行受保护备份；恢复到隔离的新路径，核对健康/账号/密钥包/旧凭据失效；停服后把 `XALLOR_DATABASE` 指向已验证恢复文件，再按维护窗口启动并通知用户重新登录。备份与秘密必须匹配。备份原文件包含历史凭据，不允许绕过 `--restore` 直接作为生产库启动。定时调度、备份加密存储与保留期、服务端秘密轮换、真实主机灾难演练及升级回滚仍待部署阶段完成。

Schema 当前为 user_version 2，首次启动建立，v1 在单个事务中升级并保留账号与会话，未知版本拒绝启动；不会删除库重建。升级前先备份。v2 增加同步快照、会话代次/授权和幂等回执，详见 [同步协议](sync-protocol.md)。恢复 v2 备份还会更换同步 generation 并要求明确恢复确认，原密文 epoch/revision 保持可解密；v1 备份仍能校验/恢复，并在服务启动时升级。退出登录只撤销当前会话族，不删除本地令牌或云数据；注销接口按用户确认列为后续功能，第一版不加入。

## 测试范围

`server` 的 JUnit 使用真实临时 SQLite、真实 loopback HTTP/CIO、实际 Angus SMTP/MIME 与本地 SMTP 接收器；生产 main 另启 JVM，注册提交后终止并重启以验证会话及密钥包持久化。只使用公开测试密码和临时密钥。故障注入通过 SQLite trigger 验证事务回滚，限额与时间边界采用可控时钟，明确区别于真实设备 E2E。

具体执行结果见 `docs/progress.md` 和 `evidence/`；写了测试不代表已通过。Android 账号 UI、远端 CI、真实邮件、TLS 部署、同步与第二台设备恢复未被这些测试覆盖。

依赖固定为 Ktor 3.6.1、SQLite JDBC 3.54.1.0、Angus Mail 2.0.5、BC 1.83。服务端依赖图含 Kotlin 2.3.21 运行时，而项目编译插件为 2.2.21；需以构建和运行结果证明兼容，不把固定版本称作已完成漏洞或许可证审计。


## 反向代理的客户端限流身份

默认继续按TCP对端限流，忽略客户端自行传入的X-Real-IP、X-Forwarded-For和Forwarded。仅XALLOR_TRUST_TLS_PROXY=true不会自动信任任何转发头。后端部署在同机代理后时，可设置XALLOR_CLIENT_IP_PROXIES=127.0.0.1；IPv6连接需显式加入::1。名单必须是实际直接连接后端的代理地址，不能写最终用户地址或任意网络范围。

匹配名单的对端若提供X-Real-IP，要求恰好一个有效IP字面量，IPv6和IPv4映射形式规范化后用于所有IP预算。非法/多值返回400 invalid_client_address/no-store；缺失头仍按代理TCP地址计数，便于内部health探针，但用户流量若忘记配置该头仍会共享代理配额。全局预算仍生效，不是放大总容量的开关。

代理必须覆盖输入头，不能沿用用户提供的值。例如单机NGINX的location内：

```nginx
proxy_pass http://127.0.0.1:8787;
proxy_set_header X-Real-IP $remote_addr;
proxy_set_header X-Forwarded-For "";
proxy_set_header Forwarded "";
```

仅示例客户端身份传递，完整TLS、请求限制、网络隔离和运维还需部署方配置。如果代理之前还有负载均衡器，须另外验证其真实对端信任配置；应用不解析多跳链。将本机loopback列为信任代理也意味着同机进程拥有该身份声明权，后端端口必须限制访问。声明代理并不验证TLS真的存在，也不完成公网验收。

依据：[NGINX反代头配置](https://docs.nginx.com/nginx/admin-guide/web-server/reverse-proxy)、[RFC7239信任边界](https://www.rfc-editor.org/rfc/rfc7239.html)。本工程只消费显式名单对端的单值X-Real-IP，不声称实现RFC7239 Forwarded解析。

邮件会话显式使用已验证发件地址的域作为Message-ID及EHLO身份，避免邮件发送前隐式推导宿主canonical主机名；不关闭SMTP目标DNS、STARTTLS或服务器证书校验。实际供应商对EHLO/发件域的策略仍需公网验收。详见[代理及邮件回归](proxy-client-address.md)。

发件域仅经语法规范化，不代表已验证域所有权、DNS记录或邮件供应商策略。2026-11-14本地新配置/SMTP身份修复的完整server51项通过，精确产物与失败保留见proxy-client-address.md。
