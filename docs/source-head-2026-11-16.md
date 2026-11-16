# 当前 HEAD 源码交付记录（2026-11-16）

这份记录只绑定当前工作树的源码快照，不把历史交付目录中的旧 manifest 当成最新版本，也不把源码归档本身当作构建或设备验收证明。

| 项目 | 值 |
|---|---|
| Git HEAD | `26974e8` (`docs(android): record invalid backup UI regression`) |
| 源码文件数 | 836 |
| 归档 | `evidence/local/source/xallor-source-2026-11-16-head.zip` |
| 归档 SHA-256 | `431caa88ad0acea8d18cfadef990c69bd2f723914eebeb03ca244629e93b011b` |
| 生成入口 | `python scripts/package-source.py --output evidence/local/source/xallor-source-2026-11-16-head.zip` |
| 归档检查 | 白名单、路径越界、链接、运行时/凭据扩展名和打包前后源文件摘要检查通过 |

本次源码包与当前文档状态一致，但仍复用本机 JDK、Android SDK、Gradle Wrapper 下载缓存和既有依赖缓存。它没有证明新机器离线构建、远端 CI、正式签名、真机或公网部署；这些边界以 [`final-audit.md`](final-audit.md) 为准。历史交付目录保持原样，旧包的 manifest 和范围不被本记录覆盖。
