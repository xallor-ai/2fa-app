# Xallor 多端客户端契约（v1 reader）

状态：契约与 JVM 参考实现已加入；鸿蒙有只读 ArkTS 参考实现（clients/harmony，见下节，设备运行未验证）；macOS 原生、小程序和浏览器 UI 尚未实现或验收。此契约保留端到端加密：服务端只保存 `sync.snapshot` 密文，客户端用密码/恢复密钥得到的 `AccountVaultKey` 解密并本地生成 OTP。仓库级跨平台定位与平台能力语义见 [architecture/cross-platform-architecture.md](architecture/cross-platform-architecture.md)；模块可移植性审查见 [architecture/platform-dependency-matrix.md](architecture/platform-dependency-matrix.md)。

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

## HarmonyOS 适配对照（`clients/harmony`，只读 spike）

契约端口在 ArkTS 侧的落点；「核心」目录不得导入任何系统 API（`scripts/check-repository.py` 强制），「入口」才使用 `@kit.*`：

| 契约端口 | ArkTS 落点 | 状态 |
|---|---|---|
| Transport | 核心：`JsonTransport` 端口 + `CloudVaultReader`（HTTPS 响应契约、3xx/Content-Type 视为协议错误、取消）；入口：`HttpsTransport`（`@ohos.net.http`，仅固定 HTTPS origin，禁用缓存，`maxRedirects: 0`，响应大小受限） | 核心逻辑有 Node 测试；入口仅编译通过 |
| CryptoEngine | 核心：`CryptoProvider` + 可移植 SHA-2/HMAC/HKDF/AES-256-GCM/scrypt/Argon2id/XALE/账号密钥，与 `account-key-v1.json`、`protocol/vectors/**` 一致；入口：熵源取 `cryptoFramework`，Argon2id 在 taskpool（`PasswordDeriver`） | 核心已验证；入口仅编译通过 |
| KeyProtection | 入口：`HuksKeyProtection`（HUKS 非导出 AES-256-GCM；信封 `版本‖nonce‖密文‖tag`，失败即关闭） | 仅编译通过；设备自检含往返与篡改拒绝 |
| VaultStorage | 入口：`FileVaultStorage`（临时文件 + fsync + 重命名）；缓存内容为 HUKS 密封的同步文档 | 仅编译通过；设备自检含覆盖写/删除 |
| SessionStore | 仅内存：access/refresh 令牌与根钥不落盘，登录流程结束后丢弃令牌（字符串无法擦除）并清零根钥；缓存只含令牌库内容 | 已实现（无持久会话是有意取舍） |
| Clock | 入口：`SystemClock`（整秒 epoch） | 已实现；未用单调时钟校正 |
| OtpReader | 核心：`generateTotp` / `remainingSeconds`（RFC 6238 + 全部向量） | 已验证 |
| Lifecycle / Clipboard | 入口：`EntryAbility.onBackground` → 页面锁定并清零内存中的密钥；`PasteboardClipboard`（仅本机、30 秒后在变更计数未变时清除）；`DeviceUserPresence`（系统 PIN/人脸/指纹 ATL3，失败即保持锁定） | 仅编译通过 |

未提供：写入/授权/清云/management proof（与 JVM reader 一致，本端只读）、恢复密钥或邮件验证码登录、QR 扫描、备份导入导出。
## 不在本阶段声明的能力

本文件不表示网页客户端、macOS、小程序、完整鸿蒙客户端、单卡投影、浏览器部署或受限第三方 session 已实现。当前只提供协议边界、只读 JVM reader、只读 ArkTS 参考实现（鸿蒙 spike）和可复用的密文格式；真实客户端需独立构建、互操作测试、锁定/取消/刷新/清云测试和安全审查。
