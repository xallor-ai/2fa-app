# Xallor 工程目标审计（2026-11-16）

本审计把目标拆成可验证交付物，保留范围边界。它不是“全目标已完成”声明；当前 Goal 继续 active。

| 要求 | 当前状态 | 证据/限制 |
|---|---|---|
| Android 应用结构、加密保险库、OTP、URI/二维码、分组、应用锁、备份 | 已实现；API30限定回归通过 | `docs/current-state.md`、API30 local/about/groups/release-lock/release-backup 证据；真机、高 OS 未完成 |
| 账号注册、真实 SMTP、默认同步、云端密文 | API30真实通过 | `docs/release-account-recovery.md`、`docs/release-account-tls.md`；公网 SMTP 暂缓 |
| 独立客户端解密与生产 JVM 重启 | 已通过限定范围 | `independent-cloud-oracle.json`、恢复/管理专项；仅公开 fixture 参数与 API30 |
| Back/切账号/同步关闭/Home 锁晚回复隔离 | 四场景限定通过 | `docs/release-account-cancel.md`；Switch/Logout 的旧 socket 被取消，未宣称已解码回调覆盖 |
| 分组、云端编辑/删除/清空、旧 generation 拒绝 | management-12 已通过 | `docs/superpowers/plans/2026-11-16-r8-cloud-management.md`、`management-12` evidence；早期失败运行保留 |
| 同包证书负例与真实回复暂停 | API30同包限定通过 | `docs/release-account-tls.md`；仅默认 AOSP30、SwiftShader |
| 本地/锁/备份回归 | 9e5 release、lock、backup 通过 | `docs/current-state.md` 与 `evidence/r8-regressions-2026-11-16` |
| 单元/集成/主机测试 | 当前 257 项：256 通过、1 权限跳过 | `evidence/final-engineering-2026-11-16.log`；不等同全设备矩阵 |
| CI | workflow/actionlint 静态检查通过；远端未执行 | `.github/workflows/verify.yml`、`evidence/final-workflows-2026-11-16-v2` |
| 可运行后端与源码交付 | 本地生产分发、源码包和证据包已 hash 固定 | `deliverables/2026-11-16-r8-account-cancel`、`deliverables/2026-11-16-r8-cloud-management` |
| 当前 HEAD 源码快照 | 已重新生成并单独记录，836 文件，SHA-256 `431caa88…b011b` | [`source-head-2026-11-16.md`](source-head-2026-11-16.md)；不覆盖历史交付 manifest |
| 高 Android 版本、真机、生物识别、物理相机 | 未验证 | 当前环境没有可用真机；API35历史尝试保留失败 |
| 公网部署、正式签名、商店发布 | 未执行 | 未获发布授权；使用 fixture origin 和临时测试签名 |
| 账号注销 | 后续功能 | 用户明确决定首版暂不加入 |

## 明确未闭合的失败

`cancel-final-01` 的新驱动完整扩展回归曾在邮箱恢复后的冷启动返回 `am start -W` timeout；系统无 ANR/crash，但根因尚未证明。后续增加了有限的前台 PID 观察，不延长产品网络超时，也没有把后续失败改写成通过。

about 套件在旧 AVD 上因硬件键盘导致 IME 初始可见而失败；新建 `xallor_ui_api30`（关闭硬件键盘/lid）后 about 7/7、groups 1/1、network 1/1 和 local 18 项通过。两种环境结果分开保存。

最终源码包和工作树必须逐项校验；本文件本身只描述当前证据，不改变任何 APK、后端或运行数据。
