# 核心格式与输入限额

2026-11-02：加密信封维持 v1，保险库文档支持 v1/v2。仅指当前本地实现，不代表账号认证/云同步协议已经冻结。

## TOTP 与 URI

RFC 6238，支持 SHA1/SHA256/SHA512，6/8 位，周期 1–86400 秒（产品输入限额），默认 SHA1/6/30。时间由调用者显式传入 Unix 秒，不对设备时钟做隐蔽网络校正。负时间拒绝；使用 64 位计数器。

密钥长度 10–128 字节。Base32 支持 ASCII 小写、正确 padding 或无 padding，拒绝非零尾部位、非法字符和错误长度。手动输入的空格整理应由输入层明确处理，URI 解析不宽松吞掉字符。

URI 最长 32768 字符；只接受 otpauth/totp，无 userinfo、端口或 fragment。查询重复键拒绝；未知键忽略且不会触发网络请求。issuer 与标签前缀不一致时拒绝。账号是任意合法标签，不限定邮箱；控制字符、冒号分隔歧义、超过 256 字符拒绝。导出使用原始标签，不用本地别名重写来源身份。

## Google 迁移

按公开格式事实独立实现最小 Protobuf reader；不包含复制自第三方应用的解析实现。字段号参考 Aegis 的 `google_auth.proto`，该格式不是 Google 对第三方兼容性的承诺。

解析版本仅接受 1；批次 1–100 张、总条目最多 1000，单页解码后最多 24576 字节，索引范围严格校验。未知字段按合法 wire type 有界跳过；重复单值字段、截断 varint、越界长度、混批、同索引不同内容拒绝。支持条目交由用户预览后选择；HOTP/未知算法/未知位数/无效条目返回跳过类别，不能偷偷转成默认算法。未收齐不得取出提交数据。

批次对象拥有密钥；重复输入的新页会释放，取消/锁定关闭全部暂存密钥。完成时将所有权转给预览层，预览取消也必须关闭。对相同内容的比较仅使用内存 SHA-256，不能持久化明文指纹索引。真实 Google App 导出扫码兼容性尚待设备验证。

## XALE v1 加密信封

所有整数为网络序（big endian）。

| 字段 | 字节数 | 值 |
|---|---|---|
| magic | 4 | ASCII XALE |
| version | 1 | 1 |
| mode | 1 | 0=随机数据密钥，1=备份密码 |
| cost | 4 | mode 0 为 0；mode 1 为 32768 |
| salt | 16 | mode 0 全零；mode 1 随机 |
| nonce | 12 | 每次加密随机生成 |
| ciphertext length | 4 | 含 16 字节 GCM tag |
| ciphertext + tag | variable | AES-256-GCM |

整个 42 字节头作为 AAD，再追加调用层的 UTF-8 上下文（用途与保险库身份），防止跨用途替换。明文最多 8 MiB，解密先验证长度、版本、mode、cost 后再执行 KDF。拒绝附加字节、截断、超限和未知版本。错误统一为无敏感内容的错误类型，无输入回显或底层异常 cause。

备份 KDF：Bouncy Castle SCrypt，N=32768、r=8、p=1、输出 32 字节，约 32 MiB 核心内存成本；仅接受这组参数，避免恶意文件引入任意计算量。这是工程起点，需目标设备性能测量和安全评审后冻结发布参数；变更须保持有界版本迁移。密码编码 UTF-8、不隐式正规化；创建要求 12–1024 个 UTF-16 code units，长度检查不代表密码强度保证。

数据密钥与原始缓冲区尽力清零，但 JVM/JCE/JSON 内部存在不可控副本，不承诺绝对内存擦除。备份密码信封不直接用于账号认证。账户密码登录与数据钥包装的独立协议已实现，见 account-key-protocol.md；完整双设备恢复与独立安全审查仍待验收。

## 保险库 JSON 文档

v1/v2 均要求 entries、groups 数组；extensions 为可选未知扩展对象，原样保留以支持未安装扩展的客户端往返恢复。令牌有稳定 UUID、issuer、account、可空 alias、Base32 secret、algorithm、digits、period、可空 groupId/iconId。顶层和条目未知非扩展字段拒绝。有效条目总数≤10000、分组≤100；重复 UUID、非法名称和悬空有效条目分组引用拒绝。

没有删除历史时编码为兼容 v1 的文档，新增可选字段为空时省略。包含删除历史时编码为 v2：`deletions` 最多 10000 条，含 tokenId/operationId/deletedAtMillis；`pendingUndo` 可空，含一个完整 token/operationId/startedElapsedMillis/bootId。删除 token ID 与有效条目互斥，tokenId 和 operationId 分别唯一，快照必须匹配一条删除标记。快照的旧分组可以已不存在，撤销时移至未分组。v1 不接受非空删除历史，未知版本拒绝。新版可读取原有 v1 文件；旧版不支持 v2，不承诺降级读库。

备份导出剥离删除历史和快照，以 v1 文档写入既定密码信封。详见 `deletion-and-undo.md`。8 MiB 文档限额保持不变。

该 JSON 只能存在解锁内存中；所有持久化通过加密信封。解密后的结构仍须校验，不能把通过 GCM 验证等同于有效业务数据。

## 原子存储

### 可携带平台资料缓存

平台资料使用既有 `extensions` 容器中的 `xallor.profile.<原始令牌 ID>` 键，不提升保险库格式版本。v1 值字段为 `version=1`、`associationKind=label_lookup`、`provider`、`host`、`remoteId`、`login`、`issuer`、`account`、`fetchedAt` 和 `paused`。`issuer/account` 必须匹配令牌的原始字段才用于显示；该关联不证明所有权。自动更新不得改变 provider/host/remoteId，也不覆盖未知版本。已知值中的未知字段保留。

备份过滤未选或已删除条目的缓存，恢复/冲突保留两份时按新令牌 ID 重映射。首次读取失败或不识别此格式时回退原始账号，不影响 OTP。键的 ID 表示与 `TokenEntry` 接受的 UUID 字符串保持一致，包括大小写；不按名称认定同一令牌。

`profile-freshness.bin` 是单独加密的派生检查时间，格式 v1 包含条目 ID、绑定内容 SHA-256 指纹与 checkedAt。它不进入云同步或备份；损坏使可选扩展停止，不重置保险库。详见 [平台资料扩展](profile-extension.md)。

Android 当前通过 `LocalVaultRepository` 将旧 `vault.bin` 迁移到 `vault-state/` 的原子记录和分开的加密对象，完成标记为加密的 `ready.bin`。保险库 JSON/可携带备份格式不变，详见 [Android 迁移](android-vault-migration.md)和[同步存储](sync-journal.md)。

EncryptedFileStore 使用进程内按路径锁和文件锁串行化读改写；加密临时文件与目标在同一目录，fsync 新文件后使用 ATOMIC_MOVE 替换，不支持原子替换时失败，不回退到覆盖写。失败删除本次临时文件，旧库保留。进程被强制终止可能留下密文临时文件，后续应用启动清理策略和 Android 文件系统断电持久性仍须集成验证。当前故障注入只验证 fsync 后、替换前失败，不冒充硬件断电测试。

## 来源

- https://www.rfc-editor.org/rfc/rfc6238
- https://www.rfc-editor.org/rfc/rfc4648
- https://github.com/google/google-authenticator/wiki/Key-Uri-Format
- https://github.com/beemdevelopment/Aegis/blob/master/app/src/main/proto/google_auth.proto
- https://www.bouncycastle.org/documentation/documentation-java/
