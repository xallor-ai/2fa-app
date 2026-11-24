# 账号密钥协议 v1

实施状态：`protocol` 与 `core:account` 实现了本节的客户端密钥/密文格式；`server` 已实现真实 HTTP 身份服务和 SQLite 原子提交，并有本地集成证据。Android 原生账号 UI、加密会话与换进程根钥恢复已接通，见 [原生账号说明](android-account.md)；云同步已接通；两个独立 Android 模拟器的密码和恢复密钥换机结果见[双设备验收记录](android-two-device.md)。格式上线前仍须目标 Android 性能与独立安全复核。

## 三类材料与所有权

账号身份使用服务端确认的规范小写 UUID `accountId`；云保险库独立随机 UUID `vaultId`，不取邮箱、昵称或第三方账号名称。设备本地加密文件的密钥与云保险库根钥独立。注册时客户端用 CSPRNG 产生 32 字节云根钥和独立 32 字节恢复钥。

| 材料 | 是否交给服务器 | 用途 |
|---|---|---|
| 用户原密码、Argon2 输出、密码包装钥、云根钥、恢复钥 | 否 | 客户端解密 |
| 密码派生的认证材料 | 仅 TLS 登录/注册/改密码请求 | 服务端再用随机盐的密码 KDF 保存 verifier；不得原样入库或日志 |
| 根钥派生的管理证明 | 仅已认证 TLS 密钥管理请求 | 服务端保存 SHA-256 verifier，防止只有邮箱会话就替换密钥包；不能作为解密钥 |
| 密钥包：公有参数、两份根钥包装密文 | 是 | 密码或独立恢复钥均可解开同一根钥 |
| 保险库快照密文、epoch、revision | 是 | 版本化同步；名称、分组、种子在密文内 |

`SecretBytes`/密钥句柄拥有独立副本，关闭后拒绝继续操作；临时输出在 finally 清理。调用方拥有 `CharArray` 密码与恢复码，使用后需清零。JVM、序列化与 UI 可能生成无法证明擦除的副本；不能声称内存取证不可恢复。

## 固定算法与格式

仅接受 profile `argon2id-v19-m65536-t3-p1-hkdf-sha256-v1`，禁止服务端输入任意成本。Argon2id v19：64 MiB、3 次、1 lane、32 字节随机盐、32 字节输出。使用 Bouncy Castle 1.83 实现；每 JVM 账号 KDF 串行，正式客户端须放到后台线程，锁定/退出后拒绝过期结果。密码为不正规化的严格 UTF-8，至少 12 Unicode 码点，最多 1024 UTF-16 单元；拒绝不成对代理字符。

设 `C(p) = xallor:account:v1:<p>:<accountId>:<vaultId>`；HKDF 为 RFC 5869 HKDF-SHA256，salt 为空（按 RFC 使用零盐），info 是指定上下文 UTF-8，输出 32 字节。

- `P = Argon2id(password, salt)`。
- 登录材料 `HKDF(P, C(password-auth))`。
- 密码包装钥 `HKDF(P, C(password-key))`。
- 密码包装 AAD 上下文 `C(password-wrap):<profile>:<base64urlSalt>`。
- 恢复包装钥 `HKDF(recoveryKey, C(recovery-wrap):<recoveryId>)`，相同字符串作为 AAD 上下文；recoveryId 为独立随机 UUID。
- 管理证明 `HKDF(vaultRoot, C(key-management))`。
- 快照钥 `HKDF(vaultRoot, C(snapshot-key):<epoch>)`，快照 AAD 上下文 `C(snapshot):<epoch>:<revision>`；epoch/revision 为正的 64 位整数。

包装与快照采用已有 XALE v1 原始密钥模式 AES-256-GCM：随机 96 位 nonce，128 位标签，头部和上下文共同认证。包装明文恰为 32 字节，密文恰为 90 字节。每次 seal 独立 nonce。只有公开互操作测试向量使用固定 nonce；正式路径无此入口。

密钥包 JSON 字段为 `version=1`、`scope`、`password`、`recoveryId`、`passwordWrap`、`recoveryWrap`；序列化上限 4096 字节，严格 UTF-8，拒绝未知字段/版本/profile，二进制字段为规范无填充 Base64URL。服务端只能引用 `protocol` 验证形状，不引入 `core:account` 解密实现。恢复码格式为 `xrk1_` 加 43 字符 Base64URL，共 48 字符，包含 256 位随机秘密，无密码派生、无账号信息。录入错误会被格式检查或 GCM 认证拒绝。

版本化备份继续使用既有 XALE 密码模式与其固定 scrypt 参数；不将旧备份成本静默替换为账号成本，也不把备份密码用于账号认证。

## 注册、登录、恢复与修改

1. 注册须先验证邮箱所有权，由身份服务确认 scope。客户端生成根钥/恢复钥与包装包，提交认证材料、管理证明及密钥包。服务器原子提交 verifiers 与包，不存根钥。恢复码必须由用户自行保存；不得把它作为邮件内容或与包一起上传。
2. 密码登录获取有界 profile/salt/scope，在客户端派生认证材料，通过 TLS 认证；获得会话后取密钥包，本地用包装钥解包。昵称修改、邮箱显示不影响上述派生。登录前参数接口已实现持久限流和未知账号同形状稳定伪参数；不承诺恒定网络时延或抵御历史参数对比推断，见[账号服务边界](server-account.md)。
3. 邮箱码只获得账号会话；本机已有根钥可继续，新设备需原密码或恢复码。用随机 session token、邮件验证码或认证材料均不能直接解开包装。全部解密材料丢失时不可恢复旧数据，禁止自动创建空云库覆盖旧数据。
4. `changePassword` 只产出替换提案：新盐、新认证材料、新密码包装，云根钥和恢复包装保持不变。持有恢复码者可在邮箱认证后解包并设置新密码。服务端已实现管理证明与近期再认证校验、revision CAS、原子更新包/verifier 并撤销旧会话；真实 SQLite trigger 故障回滚和 HTTP 集成已验。Android 已验证邮箱认证、恢复解锁及改密码 UI；该账号密钥流程与双设备换机的验证范围分别记录。
5. 改密码不撤销已被攻击者保存的旧包装+旧密码，也不撤销已泄露的根钥。根钥/恢复码泄露后的完整轮换是不同操作，需要新根钥、数据重新加密及旧设备授权撤销；当前未实现，不将普通改密码描述成泄露恢复。
6. 同步 CAS 写入密文绑定目标 `revision=expectedRevision+1`。网络重试沿用同一幂等键及原密文；冲突后重新合并、重新加密并用新幂等键。高水位/epoch/删除语义必须由同步状态机和服务器实现，AEAD 本身不检测合法旧密文回滚。清云后旧 epoch 授权拒绝，重新建云必须明确重新授权，不能自动复活。

## 攻击面与不作出的承诺

- 认证材料与包装钥用途隔离，服务器收到认证材料不等于收到解密钥。但认证材料可被重放登录，必须 TLS、禁正文日志、短期会话及限流；本协议不是 PAKE。
- 数据库泄露仍能对包装密文进行离线密码猜测；KDF 提高成本，不能保护弱密码免遭破解。服务端再次 hash 认证材料不能消除此离线包装攻击面。
- 恶意服务端可删除、拒绝服务、重放合法旧包，或欺骗用户下载恶意客户端；不宣称能抵御恶意客户端、受控设备或全部服务端回滚攻击。后续状态机须持久化已知 epoch/revision 并显式处理恢复冲突。
- 根钥管理证明属于敏感认证材料；日志/数据库只能留 verifier。邮箱会话单独不能生成它，防止把邮箱密码重置误实现成旧保险库解密。
- 算法组合与业务协议属于本项目设计，采用标准原语不等于协议经过独立密码学审计。

## 可复现验证

`scripts/account-key-vectors.py` 用 Python cryptography 49.0.0 / OpenSSL 独立生成公开夹具，Kotlin 实现使用 BC；相同参数的 Argon2、HKDF、根钥包装、管理证明和快照须跨实现一致。夹具全部为公开测试数据。

```powershell
. ./scripts/dev.ps1
./gradlew.bat -PcoreOnly check jacocoTestReport
python scripts/test-summary.py
# 已装 cryptography==49.0.0 时复算固定夹具，不修改它：
python scripts/account-key-vectors.py
```

2026-11-02：JVM 全部模块报告共 140 条、0 失败/错误/跳过（新账号 6 条、协议 4 条，未改模块复用已通过报告）。覆盖率门槛通过：账号行覆盖 107/107，协议 45/46；覆盖率不等同于完整安全审计。Python/OpenSSL 独立复算夹具一致。

API 35 x86_64 模拟器首批 ART 用例通过，三次 Argon2 派生为 4526、4275、3862 ms，恢复码解包 4 ms；整个用例 12714 ms。最大 Java 堆 192 MiB，整个测试进程 PSS 前后为 157551/213883 KiB，不能把差值当作 KDF 峰值。13 条本地设备套件及 force-stop 冷启动通过。后续原生控制器现已在后台线程串行运行，管理等待/取消与过期结果丢弃；另有账号 UI/进程恢复及控制器关闭期间网络取消的设备证据。完整已登录账号系统锁组合与 KDF 中途取消矩阵仍待验，不能让晚到根钥进入已锁定会话。

上述是模拟器兼容与一次性能观察，未覆盖真机、低内存设备、长期压力或服务端登录。不得把 4 秒左右的测试结果写成所有手机的性能承诺。

依据：[RFC 9106 Argon2](https://www.rfc-editor.org/rfc/rfc9106)、[RFC 5869 HKDF](https://www.rfc-editor.org/rfc/rfc5869)、[OWASP 密码存储与参数调优](https://cheatsheetseries.owasp.org/cheatsheets/Password_Storage_Cheat_Sheet.html)。本版 64 MiB/3/1 是项目固定配置，仍需 Android 目标设备耗时与内存验证，并非宣称所有设备已验证。
