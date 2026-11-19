# Android 源码交付入口（2026-11-18）

> 历史冻结交付入口：本轮维护后的源码与验证结果见[2026-11-19升级记录](dependency-target-upgrade-2026-11-18.md)及 `deliverables/2026-11-19-dependency-upgrade/`。本文件中的构建、哈希和验收范围不随当前源码自动更新。

本次交付冻结本文件及已完成治理的源码，再从源码 ZIP 独立解压构建。归档内容与工作树的绑定、实际构建结果由归档外的 `MANIFEST.json` 记录；包内文档不预填 ZIP 自身摘要，也不把打包成功当作构建成功。

## 交付文件

主工作树的交付目录为 `deliverables/2026-11-18-android-handoff/`：

| 文件 | 内容 |
|---|---|
| `xallor-source-2026-11-18.zip` | 源码、测试、构建脚本、文档、设计与第三方声明；内含逐文件长度和 SHA-256 的 `SOURCE-PACKAGE.json` |
| `MANIFEST.json` | 完整 sourceCommit、源码树绑定、ZIP SHA-256、文件数、构建命令与退出码、JUnit/覆盖率/产物校验、环境复用范围 |
| `VALIDATION.md` | 面向交接者的实际验证摘要、日志入口、限制及构建产物清单 |

`MANIFEST.json` 是本次执行结果入口：验收时检查其完成状态、失败列表和验证记录。证据放在 `evidence/local/android-handoff-2026-11-18/`；这些外部文件不在源码 ZIP 内。11-16/17 的旧包不覆盖、不改名冒充新包。

## 冻结与归档

1. 文档修订提交后，记录干净工作树的完整提交号；源码包白名单内文件须属于该提交；关联提交时通过 `.gitattributes` clean 规则比较 Git blob ID（`git hash-object --path=<相对路径> --stdin`），不将 Windows CRLF 与仓库 LF 误称原始字节相同。
2. 使用归档工具独占创建新 ZIP：

   ```text
   python scripts/package-source.py --output deliverables/2026-11-18-android-handoff/xallor-source-2026-11-18.zip
   ```

3. 独立核验 ZIP 无重复/越界/链接条目；内部清单逐文件长度和 SHA-256 必须与 ZIP 及冻结工作树原始字节一致；Git 提交关联另按规范化 blob ID 核验。外部清单记录原始字节/规范化比较方式及存在行尾差异的文件，不改写 ZIP 内字节。源码包不包含 build、工具缓存、Git 元数据、运行数据库、证据或凭据。
4. 解压至原工作树之外的新目录，先核验源码、确认初始没有项目 build、`.gradle`、`.kotlin` 和 `local.properties`，再开始构建。

## 独立目录构建

使用归档自身 Wrapper 与脚本，开启严格依赖验证，禁用项目构建缓存和配置缓存。核心与 Android 分阶段串行执行，实际完整命令、耗时和退出码写入清单。验证范围包含：

- Python 工程 UT、编译测试签名发现检查。
- 14 个 JVM 模块的 check、单测、JaCoCo 门禁及后端分发 ZIP。
- Android debug/release 单测、两种 lint、Debug/androidTest、R8 Release 及独立 UID 驱动构建。
- 实际运行依赖 inventory、APK/后端 ZIP 的许可正文及对应源码、实际 manifest/包门禁。
- 构建前后所有归档源码字节不变；JUnit XML 只从新目录本次执行结果读取，不复用旧工作树报告。

该目录复用同一 Windows 主机的 JDK、Android SDK、Python 及 Wrapper/依赖下载缓存；不复制旧项目编译输出。它证明源码目录独立和禁缓存重建，不代表新机器、全新下载、离线构建或独立 Git 检出。

## 接受边界

现有代码/SDK/测试资源治理见[闭合审查](reviews/2026-11-18-resource-governance-closure.md)，API30 云恢复的冻结 APK 证据见[24 组合矩阵](reviews/2026-11-18-cloud-recovery-matrix.md)。本次新构建产物另算 SHA-256，不继承旧 APK 的设备验收。Release 构建不等于正式签名、商店发布或上线授权。

真机、高 OS、真实 SMTP/TLS 投递、远端 CI 和正式发布仍单独验收；多端新特性按用户决定延期。静态依赖/源码白名单检查不等于发布者认证或完整秘密扫描。
