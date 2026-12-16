# Xallor 验证器 · HarmonyOS 适配验证版

状态：**只读 spike（Issue #8）**。密码登录 → 读取云端密文快照 → 在客户端解密 → 本地计算 TOTP。它不是完整客户端：没有写入/同步上传、注册、改密、恢复密钥或邮件验证码登录、扫码导入、备份。iOS 不在范围内。

> **用 DevEco Studio 打开时请选择本目录（`clients/harmony`），不要打开仓库根目录。**
> 仓库根是跨平台产品仓库（Android/Kotlin、服务端等），根目录没有 `build-profile.json5`，所以直接从仓库根克隆/打开会提示“选择一个 OpenHarmony 或 HarmonyOS 项目”。先克隆仓库，再 `File → Open…` 选 `clients/harmony`。

## 结构

```text
clients/harmony/
  build-profile.json5        应用级构建配置（compatibleSdkVersion 5.1.0(18)，runtimeOS HarmonyOS）
  AppScope/                  应用信息（bundleName com.xallor.app）与图标
  core/                      HAR：可移植 ArkTS/TS 核心（模块名 xallor_core），不得导入任何系统 API
    Index.ets                对外导出（不含 sealInternal：固定 nonce 封装仅供向量复现）
    src/main/ets/            crypto/ otp/ account/ sync/ util/
    test/                    Node 测试（对照 Golden Vectors 与 node:crypto），不参与 hvigor 打包
  entry/                     HAP：UI 与平台适配器
    src/main/ets/platform/   Ports 接口与各适配器（HUKS、文件、剪贴板、HTTPS、系统认证、taskpool）
    src/main/ets/app/        AppController（登录/缓存/锁定/显示模型）、SelfTest（设备自检）
    src/main/ets/pages/      Index（登录 → 令牌列表，倒计时，点按复制）
  tools/gen-sha-constants.mjs  一次性生成 SHA-2 常量（已生成的结果在 core 中，平时不运行）
```

## 在 DevEco Studio 中构建与运行

1. `File → Open…` 选择 `clients/harmony`，等待 `ohpm install` 完成（本工程自身只依赖本地 `core` HAR，没有第三方 ohpm 依赖；hvigor 工具链自身的依赖由 DevEco 处理）。
2. 真机/模拟器运行需要签名：`File → Project Structure → Signing Configs` 勾选自动签名（需登录华为开发者账号）。**签名材料由 DevEco 保存在用户目录，不要提交到仓库**（`.gitignore` 与 `scripts/check-repository.py` 会拒绝 `.p12/.p7b/.cer/.csr` 以及 `build-profile.json5` 中的 `signingConfigs`）。
3. 运行 `entry`。首页填写服务地址（必须是 `https://host[:port]`，不含路径）、邮箱和密码。

命令行（Windows，路径按本机 DevEco 安装调整）：

```powershell
$d = 'C:\Program Files\Huawei\DevEco Studio'
$env:DEVECO_SDK_HOME = "$d\sdk"
$env:PATH = "$d\tools\node;$d\tools\ohpm\bin;$d\tools\hvigor\bin;$env:PATH"
cd clients\harmony
ohpm install --all
hvigorw assembleHap --mode module -p product=default -p module=entry@default --no-daemon          # 未签名 HAP
hvigorw assembleHar --mode module -p product=default -p module=xallor_core@default --no-daemon     # core HAR
```

## 测试

可移植核心不需要设备，只需 Node 24（`node:crypto` 的 `argon2Sync` 与原生类型剥离）：

```powershell
python scripts/harmony-vectors.py          # 独立 Python 重算并校验 protocol/vectors（需 scripts/requirements-crypto.txt 中固定版本的 cryptography）
cd clients/harmony/core
node --import ./test/register.mjs --test test/*.test.ts
```

覆盖：SHA-1/256/512、HMAC、HKDF、PBKDF2、BLAKE2b、Argon2id、scrypt、AES-256-GCM 与 `node:crypto` 的逐字节对照；`core/account/src/test/resources/account-key-v1.json` 全部字段（Argon2id、密码/恢复解封、管理证明、快照逐字节重封）；`protocol/vectors/otp/totp-v1.json` 与 `protocol/vectors/crypto/xale-v1.json`；以假服务器端到端运行 `CloudVaultReader`（登录、读取、head 撕裂拒绝、禁用云、重定向/Content-Type/网络错误、取消）；严格同步文档解码与缓存编码往返；服务地址校验。CI 的 `harmony-core` job 在 Linux 与 Windows 上运行同样的命令。

## 设备自检（首页“运行设备自检”）

构建通过不代表适配器在设备上正确。自检在设备上核对：RFC 6238 向量（SHA1/256/512）、系统随机数、taskpool 工作线程中 Argon2id 对公开账号向量的结果与耗时、HUKS 密封/解封往返与篡改拒绝、原子文件存储。不输出任何秘密。

## 安全设计要点

- 根钥与令牌密钥只在内存：登录结束清零根钥；`AppController.lock()` 清零令牌秘密。应用进入后台（`onBackground`）即锁定。
- 本地缓存（可选，失败则仅内存）= 同步文档经 HUKS 非导出 AES-256-GCM 密封后原子写入；读取前必须通过系统 PIN/人脸/指纹（ATL3）。任何失败都保持锁定，从不写明文。
- 网络：只访问用户配置的单一 HTTPS origin；禁用缓存与重定向；响应大小受限；错误文案固定，不回显服务端或解析器内容。
- 剪贴板：仅限本机，30 秒后若剪贴板变更计数未变则清除（该计数无需读取权限）。
- 不记录日志中的秘密；密码输入框关闭复制。

## 已知限制（未验证/未做）

- **未在真机或模拟器上运行过**（本机没有安装系统镜像）。HUKS AES-GCM 的 tag 约定、系统认证弹窗、剪贴板清除、taskpool 中的 Argon2id 耗时都需要先跑一次设备自检确认。
- `@ohos.net.http` 的 `maxRedirects` 自 API 23 起生效；更低系统版本可能跟随重定向。
- 没有窗口防截屏；没有 cryptoFramework 加速（仅熵源使用系统 API）；Argon2id 使用 64 MiB 可移植实现，设备上耗时未知。
- 没有 ArkTS 侧单元测试（`@ohos/hypium` 需要联网安装）；核心逻辑由 Node 测试覆盖，入口适配器由设备自检覆盖。
- HAP 未签名、未上架；仅支持 phone/tablet。
- 构建期有若干 ArkTS 提示（API 可能抛出异常——调用处均按失败即关闭处理；`createRandom` 并非所有设备形态都支持）。
