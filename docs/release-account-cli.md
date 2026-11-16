# 配置 R8 账号验证入口

2026-11-16当前扩展结果见[full-03](release-account-full.md)：同9e/ff0、新f89d驱动的12业务native＋4环境控制及全收尾通过。Windows调用前先执行 `. ./scripts/dev.ps1` 配置正常TEMP/TMP，避免继承8.3别名导致JDK Unix socket创建失败。发现已有独立驱动仍拒绝；新阶段标签 `driver-preflight` 不改变所有权规则。下方旧驱动结果和失败继续按各自范围保存。

入口：`scripts/android-release-account-tests.py`。由独立 UID 驱动实际发布 APK，通过本地 HTTPS 转发访问生产 `ServerMainKt` 分发和真实 SMTP 接收器。当前覆盖注册、默认同步、云端条目读回、不同 PID 的账号/OTP 持久化、退出后密码登录，应用锁 OFF。四项默认信任 TLS 控制属于环境检查，不能代替产品 APK 的证书负例。

可选扩展已原生实跑：`--verify-cloud` 独立解密实际云上传并验证生产JVM重启前后旧/新会话；再加 `--verify-recovery` 逐次重装自有产品，验证密码、邮箱＋密码、邮箱＋恢复密钥三种空安装恢复与负例/冷OTP。精确新驱动和结果见[恢复专项](release-account-recovery.md)。下方默认入口描述仍仅计基础注册路径。

同包证书与主机响应控制也已实跑：`--verify-product-tls` 验证受控wrong-SAN/未知issuer下的真实App行为、独立零HTTP窗口及同安装正常重试；`--verify-response-hold` 精确标记独立reader，暂停真实生产回复再核原始字节和云解密。均要求 `--verify-cloud`。后者只证明host集成；App取消专项见下段，证书/host控制的原始边界见[证书与响应控制](release-account-tls.md)。

`--verify-cancellation` 默认执行四个真实App晚回复场景：Back取消、A未回包时B登录/数据commit、同步OFF局部修改后退出、应用锁ON的Home/真实PIN。需 `--verify-cloud`；`--cancellation-mode`仅供显式诊断。新7a0驱动的取消专项5业务/4环境已实跑，但同驱动完整扩展回归在邮箱恢复冷启动超时被拒绝，不能以专项成功补齐其恢复/TLS回归。原输入/失败/元数据标签差异及具体锁边界见[取消专项](release-account-cancel.md)。

## 运行条件

- Python3.12、JDK17、Android SDK；`JAVA_HOME` 和 `ANDROID_HOME` 可设置，也可传 `--java`/`--sdk`。二进制 Manifest 检查使用该 SDK 的 `build-tools/36.0.0/aapt2`；禁止用 Python `-O` 跳过断言门槛。
- 安装 hash-pinned 的依赖，包含 cryptography49 和 psutil7.2.2：

```powershell
python -m venv runtime/account-acceptance-python
runtime/account-acceptance-python/Scripts/python.exe -m pip --isolated install --disable-pip-version-check --no-cache-dir --index-url https://pypi.org/simple --only-binary=:all: --require-hashes -r scripts/requirements-crypto.txt
```

Linux 使用虚拟环境的 `bin/python`。新依赖输入取自对应 PyPI 版本的官方 wheel SHA256，属于下载字节固定，不代表发布者签名。

- 专用 `xallor_tls_*` AVD，完整 `system-images;android-30;default;x86_64`，保留原系统 CA；当前仅此镜像的引导经过原生验证。通过标准 `avdmanager create avd --name xallor_tls_ci_api30 --package 'system-images;android-30;default;x86_64' --device pixel_2` 创建，并核对 `config.ini` 的 `image.sysdir.1` 解析到指定 SDK 的该镜像。不得复用此前 remount/verity 失败的实验 AVD。
- 无其他模拟器，5554/5555 无监听。AVD 无预设设备凭据，产品及独立驱动均未安装；发现已有安装会拒绝。`--reset-test-data` 仅授权清理本轮安装的测试包。
- 产品配置 `-PaccountOrigin=https://127.0.0.1:18443` 后构建 R8 release；临时签名只用于独立测试副本。独立驱动为 `device-tests` 的 debug APK，target package 必须是其自身。服务端使用生产 `distZip`，不得以 AndroidAccountHarness 替代。

## 调用

以下 SHA 必须来自已核对的构建/交付清单。输出目录须不存在，且位于私密 runtime 以外。

```powershell
python scripts/android-release-account-tests.py `
  --app-apk <signed-release.apk> --app-apk-sha256 <approved-sha256> `
  --driver-apk <device-tests-debug.apk> --driver-apk-sha256 <approved-sha256> `
  --server-distribution <server.zip> --server-distribution-sha256 <approved-sha256> `
  --avd xallor_tls_ci_api30 --output evidence/local/r8-account-network `
  --allow-system-ca-bootstrap --reset-test-data
```

入口先核对文件哈希与实际二进制包名/Instrumentation target，再创建环境。产品复用 release Manifest 门槛，非 debuggable、禁明文、无测试信任配置。两个安装点再次核对文件哈希。

产品未安装时，root 将原 CA 复制到本轮专用目录并加入一枚临时根，以 bind 视图提供系统信任；随后 unroot，确认 UID2000 后才安装产品。不改 SDK 基础镜像。根/叶证书私钥、服务端秘密和 SQLite 仅在新建的 `runtime/release-account-<uuid>` 中，输出证据不含该目录；退出删除已知私密密钥和服务器秘密，不递归删除未知文件。

SMTP 桥只接受本轮 case/email/用途/严格递增序号，真实邮件中的验证码只交给驱动自己的临时文件。缺失文件用 shell-v2 的独立退出状态识别，不使用合流的 exec-out 诊断。禁止产品私有文件读取、完整 UI dump 和可能显示恢复密钥的截图。

## 成功与收尾

同时要求原生 JUnit、严格布尔 proof、不同产品 PID、一次真实 SMTP 投递和四项独立转发计数成立。清理独立尝试卸载自有产品/驱动、恢复 IME、撤销自有 reverse、停止模拟器/隔离 ADB/生产 JVM、清理私密材料、复核 SDK 摘要。任何必要清理失败都使 `report.passed=false` 且进程返回1。

进程跟踪按 PID+创建时间验证已观察的直接父子关系，原启动器退出后仍可清理已捕获子进程；不按名字终止其他进程。前后另做只读宿主进程与 OS TCP 监听表检查。权限不足/未知名称不能算通过；Windows VBS Secure System 在 psutil 中可能空名，只有 CIM 核对该 PID 的名称、父4、Session0、无可执行路径后，才在 `kernelProcessExceptions` 中记录这一系统例外。后验范围是可见宿主进程/监听表，不是内核 Job/container 包含性保证。

`.github/workflows/verify.yml` 新增独立 `android-r8-account-network` job，重建 fixture-origin 发布包/生产服务并运行此入口。上传目录不含 runtime。Actions/actionlint 静态检查与远端实际执行分别记账：本轮仅本机 Windows 原生验证，Linux/远端 CI 未执行。

完整计划仍开放：新设备/邮箱解密、独立客户端密文核对、清云/并发/晚响应身份隔离、产品证书负例，以及新 APK 的本地/锁/备份回归均需各自实测。账号注销按用户决定列为后续功能。公网邮件暂缓，无真机，不发布商店。
