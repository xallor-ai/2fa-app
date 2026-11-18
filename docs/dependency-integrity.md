# 依赖版本与文件完整性

Gradle依赖采用两项独立控制：严格版本锁固定解析结果；`gradle/verification-metadata.xml`以SHA256核对依赖文件及POM/module元数据。正常构建不自动更新清单，不允许通过宽泛trusted-artifacts、弱摘要或替代签名信任放行。

## 范围

- `gradle/locks/enabled/`与`disabled/`分别保存启用/移除资料扩展的锁。每组20个项目，包含16个功能模块、根项目及Gradle隐式建立的core/extension/provider父项目。使用`LockMode.STRICT`，未记录的新配置也会失败。
- 组件图采集按固定点遍历晚注册配置；不能把AGP项目的多种产物直接当作单一文件集合。Kotlin的`*DependenciesMetadata`是孤立声明，其版本可能来自另一输入图的BOM，因此不单独解析；实际compile/runtime/工具图仍须完整成功，不忽略未解析依赖。
- 文件校验覆盖Gradle管理的插件、编译/测试工具、运行依赖及其元数据。Linux/Windows的aapt2分类器均显式采集，但本机下载/校验Linux分类器不等于Linux执行或远端CI通过。SDK/JDK/模拟器等非Gradle下载仍由各自工具流程管理。
- 初次校验值来自当前下载/缓存基线。运行依赖另与既有许可审查清单逐文件交叉核对；其他构建工具的首次观测摘要不代表独立发布者认证、PGP校验或漏洞审计。最初建立门禁时没有升级业务依赖；之后的有意升级另见[依赖与目标平台升级](dependency-target-upgrade-2026-11-18.md)，仍按下面候选生成/严格复验契约执行。

官方机制：[版本锁](https://docs.gradle.org/current/userguide/dependency_locking.html)、[依赖校验](https://docs.gradle.org/current/userguide/dependency_verification.html)。项目实际行为以固定的Wrapper及本阶段执行记录为准。

## 正常构建与更新

普通构建及CI明确使用`--dependency-verification strict`，不得携带写入参数。可执行源码策略检查：

```text
python scripts/check-dependencies.py --inventory build/reports/third-party/inventory.json --output evidence/local/dependency-policy.json
```

它检查两种锁状态、校验策略与已审查运行依赖的一致性，不执行Gradle，也不证明整个工具链的发布者身份。实际构建和负向测试分开记录。

依赖有意升级时，先审查版本/来源/许可变化，再在本机明确生成两套候选：

```text
gradlew.bat resolveDependencyBaseline :app:parseDebugLocalResources :app:parseReleaseLocalResources :device-tests:parseDebugLocalResources --write-locks --write-verification-metadata sha256
gradlew.bat -PprofileExtensions=false resolveDependencyBaseline :app:parseDebugLocalResources :app:parseReleaseLocalResources :device-tests:parseDebugLocalResources --write-locks --write-verification-metadata sha256
```

上述资源任务会触发AGP在任务执行时才登记的空`androidApis`配置；单独遍历已知配置不足以保证它被记录。新增其他晚注册配置时，在生成阶段带上实际触发任务。随后检查新增摘要来源、对照运行依赖许可清单，去掉写入参数重新执行严格构建。不能把上游文件变化直接补进清单来消除失败；未知/改变的依赖必须先确认。11-18本轮disabled首次strict因该空配置缺锁而拒绝，补采集前后所有组件行和verification原始字节不变，保留原失败，不改为宽松锁。

## 真实负向证明

```text
python scripts/test-dependency-guards.py --output evidence/local/dependency-guards
```

该脚本使用同一固定Wrapper，在独立本地Maven诊断项目上执行正常/改写JAR/偏离锁版本/恢复等情形。只改写新建fixture的仓库文件，不编辑既有缓存；保存实际Gradle返回码、日志与摘要差异报告。它证明的是Gradle控制机制，不是App运行、真正上游遭篡改、发布者身份或远端CI验收。Python优化模式会被拒绝，避免移除assert造成虚假通过。

阶段证据：`evidence/dependency-integrity-2026-11-12/`。采集歧义、缺失晚配置等初始失败保留；只有终态成功且清单未被普通构建改写的记录，才能更新验收状态。历史交付APK、源码包和设备回执保持原候选范围。
