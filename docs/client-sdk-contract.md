# Xallor 多端客户端契约（v1 reader）

状态：契约与 JVM 参考实现已加入，macOS 原生、鸿蒙、小程序和浏览器 UI 尚未实现或验收。此契约保留端到端加密：服务端只保存 `sync.snapshot` 密文，客户端用密码/恢复密钥得到的 `AccountVaultKey` 解密并本地生成 OTP。仓库级跨平台定位与平台能力语义见 [architecture/cross-platform-architecture.md](architecture/cross-platform-architecture.md)；模块可移植性审查见 [architecture/platform-dependency-matrix.md](architecture/platform-dependency-matrix.md)。

## 能力边界

`CloudVaultReader` 是只读快照读取器：

1. 调用方先用账号密码或恢复密钥完成客户端解包，得到 `AccountVaultKey`；邮箱验证码单独只建立账号会话。
2. reader 请求 `GET /v1/sync/head`、`GET /v1/sync/snapshot`，要求 enabled、非 confirmation、revision>0。
3. reader 校验两次 head 一致后用客户端密钥解密 `SyncDocument`，服务端不会看到令牌名称、种子或六位码。
4. 返回的 `CloudVaultSnapshot` 必须由调用方关闭；关闭后再次复制被拒绝，重复关闭安全。已发布快照和已复制文档独立持有，不随reader关闭失效；调用方根钥始终归调用方。reader关闭取消在途HTTP并通过共同门禁拒绝未发布结果，没有authorize、PUT、clear或management proof方法。

网页卡片可在此之上自行实现 UI，并在本地按 `period` 计算验证码。它不需要 Android 在线，但浏览器端的可见字符串、运行时内存和 XSS 风险不能承诺物理擦除。

## 当前 API 与安全限制

- 现有同步 API 是整库密文粒度；reader 获得根钥后可以读取整库。隐藏编辑按钮不等于服务端 read-only 权限。
- 若要把权限限制到单卡，需要新版本的独立加密投影/卡片密钥、受限 session capability 和撤销设计；不得把全库根钥交给任意第三方页面。
- 浏览器部署应优先使用同源反向代理。跨域模式必须实现明确 origin allowlist、OPTIONS 和 CSRF/会话策略；当前服务没有通配 CORS，也没有静态网页路由。
- `SyncVersion.epoch/revision` 当前是 JSON `Long`，现已限制在 JavaScript 安全整数 `<= 9007199254740991`；未来超过该范围必须发布十进制字符串格式的新协议版本，不能直接把任意 Long 转成 JS Number。

## 平台适配接口

各平台实现下列职责，不能复用 Android 文件锁或 Activity 细节：

```text
Transport            -> HTTPS、响应限额、取消、刷新单飞
CryptoEngine         -> Argon2id/HKDF/XALE/AES-GCM，与 account-key-v1 vectors 一致
KeyProtection        -> Android Keystore / macOS Keychain / HarmonyOS 安全存储 / Web 会话保护
VaultStorage         -> 平台本地加密缓存、锁定清除、原子替换
SessionStore         -> access/refresh 生命周期，不把 root key 当普通会话
Clock                -> period、过期、撤销窗口和 boot/monotonic 时间
OtpReader            -> 本地解密后按算法、digits、period 生成 code
```

`OtpReader` 是 OTP **生成**边界，不是二维码扫描。扫码/导入、BackupStorage、Lifecycle、Clipboard 等扩展语义见 [architecture/cross-platform-architecture.md](architecture/cross-platform-architecture.md)；同名端口必须与该文一致，扩展项不要求本表增列接口。

现有 `docs/account-key-protocol.md`、`scripts/account-key-vectors.py`（`cryptography==49.0.0`；默认复算校验，`--write` 仅再生夹具）和 `core/account/src/test/resources/account-key-v1.json` 是互操作基线。新增 SDK 必须补齐严格 UTF-8、Unicode 密码长度、Base64URL、AAD、数值边界、错误拒绝和清云/冲突向量；不能静默降级 Argon2id 或改用服务端明文 OTP。

## 不在本阶段声明的能力

本文件不表示网页客户端、macOS、鸿蒙、小程序、单卡投影、浏览器部署或受限第三方 session 已实现。当前只提供协议边界、只读 JVM reader 和可复用的密文格式；真实客户端需独立构建、互操作测试、锁定/取消/刷新/清云测试和安全审查。
