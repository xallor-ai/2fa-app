# 源码交付与独立目录构建

本文件保留通用方法与历史构建。[11-18 冻结交付](source-handoff-2026-11-18.md)有独立解压构建结果；[11-19 维护归档](dependency-target-upgrade-2026-11-18.md)只校验归档内容。后续提交不会更新这两个快照。

源码交付包含 Android、核心模块、后端、测试、CI、构建脚本、设计规范和第三方原始声明/对应源码。工具缓存、构建输出、运行数据、Git 元数据与测试证据单独管理，不混入源码包。包内文档的 `evidence/` 链接需要配套证据目录；不能把源码包本身当作验收证明。

```text
python scripts/package-source.py --output evidence/local/source/xallor-source.zip
```

使用新路径，已有文件不会覆盖。`SOURCE-PACKAGE.json` 列出每个归档条目的长度和 SHA-256；归档固定排序、时间与文件权限，同版本 Python/zlib、同输入可重复生成相同字节。`gradlew` 保留 Unix 可执行位。打包前后核对文件清单与哈希，拒绝过程中发生的源文件变化。

仅允许明确列出的工程目录与根文件，排除 build/runtime/cache；源码位置发现密钥库、环境凭据文件、数据库或 APK 时直接拒绝。链接与路径越界需要单独审查。这些检查不等于完整凭据扫描，源码中的硬编码内容仍须代码审查。

2026-11-11治理：根文件纳入 `.gitattributes`；服务端使用的 `.secret` 扩展名（含大小写变体）也直接拒绝，测试夹具验证不会产生输出归档。Git候选另由 `scripts/check-repository.py`核对，打包排除不等于Git排除。历史源码包与本轮工作树的差异保留，不改写旧归档。

独立目录验证需从归档解压到新目录，按 manifest 校验所有内容，配置 JDK 17 和 Android SDK，使用归档自身 Wrapper，在没有原项目 `build/`、`.gradle/`、`local.properties` 的条件下构建。例如：

根 `check` 另需Python3.11+执行编译签名检查；默认Windows使用 `python`，其他平台使用 `python3`，可通过 `-PpythonExecutable=绝对路径` 覆盖。`:app:assembleDebug`等指定任务不自动等价于根check或设备验收。

```text
gradlew.bat --no-build-cache --max-workers=1 --no-parallel thirdPartyInventory :app:assembleDebug :app:assembleRelease :app:testDebugUnitTest :app:lintRelease
```

随后在该目录检查实际 APK manifest、运行许可证及测试报告；输出放到该目录自己的 build 下。使用已有 SDK、下载依赖缓存和 Wrapper 发行包时必须明确记录，它只证明源码目录独立，不证明全新机器离线安装、全新下载或 Git 检出已验证。独立目录构建结果以实际终态日志为准，不凭归档成功预先认定。

2026-11-12源码目录复验：首次实际构建暴露Python发现门禁的Windows长路径读取失败，现使用扩展路径根并加入真实长目录的正/负元数据回归。原失败与限定218类/290注解复核保留，完整修复后构建另验；参见[独立源码验证](independent-source-build.md)。


## 历史：2026-11-12独立源码目录与当时R8候选

修复后681文件源码包bdcbfd…解压到第二个初始无输出目录，禁用Gradle构建/配置缓存：14个JVM模块361项、全部90%覆盖率门禁、后端distZip通过（9m43s）；App debug/release各65项、两种lint均0错误18警告、R8和独立UID驱动构建通过（12m04s），构建期间源文件未变。Python112项通过。首轮Windows长路径读取失败保留，修复没有跳过类或降低门禁。

当前R8 unsigned cceb5c…，临时测试签名c4879f…、驱动c01663…，API30非root独立UID本地界面1项通过（flow21.66s/总78.81s）：独立OTP、编辑、force-stop新PID2229→2322、删除撤销；app非debuggable、未读生产私有文件，测试安装/AVD/ADB清理完成。实际manifest、release91依赖/10许可正文及后端26依赖/14正文/邮件对应源码核对通过；临时私钥删除、546个原包内容条目不变。后端重新构建ZIP与历史89e4f2…字节一致。

新目录debug c3f0e6…的11个DEX条目与上一五组通过的f46142…不同，故不继承其设备五组为新包实跑。当前release只验本地且应用锁OFF；正式账号origin未配置，公网账号/邮件、系统认证/恢复完整release、高版本真机、正式签名和远端CI仍未完成。源码目录独立但复用同一宿主/JDK/SDK/依赖缓存/TEMP，位于原工作区之下，不能当新机或独立Git检出验证。详情及精确归档/证据见[独立源码验证](independent-source-build.md)和 `evidence/source-release-refresh-2026-11-12/`。


## 2026-11-12依赖完整性治理

新增双变体严格版本锁、Gradle SHA256/POM元数据校验及CI策略/真实拒绝探针。普通严格构建不带写入参数；不同变体保留原有不同解析版本，不合并成一套。采集歧义、晚注册配置缺锁和首轮探针文字匹配失败均保留。首次工具摘要不等于发布者认证，远端CI未运行。证据及本地源码基线见[依赖治理](dependency-integrity.md)与 `evidence/dependency-integrity-2026-11-12/`，不继承新APK的完整设备验收。
