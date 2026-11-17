# 历史源码交付记录（2026-11-16 / 20e1495）

这份记录只绑定下列历史源码快照，不代表后续治理HEAD。源码归档本身不作为构建或设备验收证明；新治理的状态见current-state.md和实施计划。

以下值已按归档清单核对；新归档必须使用新名称，历史包不覆盖。

| 项目 | 值 |
|---|---|
| Git commit | `20e14954e76c343558d21c43e2a12595dc034b72` |
| 源码文件数 | 837 |
| 归档 SHA-256 | `f3e97b63182b09b4330cd5b53182fd9065514c63fe7b55effb6cf7a3ccb41ec9` |
| 归档 | `evidence/local/source/xallor-source-2026-11-16-current.zip` |
| 归档清单 | `evidence/local/source/xallor-source-2026-11-16-current.json` |
| 生成入口 | `python scripts/package-source.py --output evidence/local/source/xallor-source-2026-11-16-current.zip` |
| 归档检查 | 白名单、路径越界、链接、运行时/凭据扩展名和打包前后源文件摘要检查通过 |

该历史源码包复用本机JDK、Android SDK、Gradle Wrapper下载缓存和既有依赖缓存，没有证明新机器离线构建、远端CI、正式签名、真机或公网部署；这些边界以其原manifest和 [`final-audit.md`](final-audit.md) 为准。后续文档和代码修改不自动更新该包。
