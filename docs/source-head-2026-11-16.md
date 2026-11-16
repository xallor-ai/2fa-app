# 当前 HEAD 源码交付记录（2026-11-16）

这份记录只绑定当前工作树的源码快照，不把历史交付目录中的旧 manifest 当成最新版本，也不把源码归档本身当作构建或设备验收证明。

API36 收尾治理后的最新快照另记在 `evidence/local/source/xallor-source-2026-11-16-post-api36.json`，归档为 `xallor-source-2026-11-16-post-api36.zip`；它绑定提交 `5f1e272`、839 个源码文件和该清单中的 SHA-256。

| 项目 | 值 |
|---|---|
| Git HEAD | 以本文件所在提交为准 |
| 归档 | `evidence/local/source/xallor-source-2026-11-16-current.zip` |
| 归档清单 | `evidence/local/source/xallor-source-2026-11-16-current.json` |
| 生成入口 | `python scripts/package-source.py --output evidence/local/source/xallor-source-2026-11-16-current.zip` |
| 归档检查 | 白名单、路径越界、链接、运行时/凭据扩展名和打包前后源文件摘要检查通过 |

本次源码包与当前文档状态一致，归档清单在生成后记录文件数和 SHA-256；仍复用本机 JDK、Android SDK、Gradle Wrapper 下载缓存和既有依赖缓存。它没有证明新机器离线构建、远端 CI、正式签名、真机或公网部署；这些边界以 [`final-audit.md`](final-audit.md) 为准。历史交付目录保持原样，旧包的 manifest 和范围不被本记录覆盖。
