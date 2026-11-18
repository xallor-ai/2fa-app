# 剩余14条版本与SDK提示实际升级计划

> 执行方式：按可独立验证切片顺序实施；Gradle/AVD串行，独立审查另行记账。

**Goal:** 实际升级剩余lint所指稳定依赖和target SDK，修正兼容性问题，保留严格锁、摘要和许可门禁。

**Architecture:** 保留E2EE、现有模块和身份/任务门禁。版本升级通过现有resolveDependencyBaseline生成候选，审核实际runtime制品和许可后再用strict无写入参数构建；target37单独迁移平台行为和包门禁。

**Tech Stack:** Kotlin/Compose、Gradle 9.3.1、Android、JUnit、Ktor。

**Spec:** 用户要求继续定位修正剩余14条；原提示见docs/lint-review-2026-11-18.md，原依赖更新契约见docs/dependency-integrity.md。

## 约束

- 不全局屏蔽lint，不新增宽泛dontwarn，不降低覆盖率/测试发现或APK安全门禁。
- enabled/disabled两组锁分别维护，保留旧摘要和冻结交付。
- 新摘要是首次观测而非独立发布者认证；runtime需核POM、来源、许可和字节。
- 不把编译或API30通过视为API37/真机验收；记录新APK哈希及未验收项。

## 切片

- [x] 1. 取得官方Maven稳定metadata与发布说明，记录旧版/候选/来源。现已核实BOM2026.09.00、Activity1.13.0、Lifecycle2.11.0、Camera1.6.2、UIAutomator2.4.1、JUnit6.1.3、ZXing3.5.4。
- [x] 2. 先升级ZXing、UIAutomator和JUnit测试栈；修改app/device-tests及必要的共同测试引擎声明，生成两组候选锁和校验数据。review第三方catalog运行制品与许可；严格构建、单测/发现检查/驱动编译通过后提交。
- [x] 3. 升级Compose/Activity/Lifecycle/Camera同族组件；核实最小Kotlin/AGP要求，有实际阻断才做必要工具链迁移。更新候选锁/许可并执行双变体单测、lint、Debug/androidTest/R8、移除profile构建和相应设备回归。
- [x] 4. target37：审查Android17行为变化，维护app/独立驱动与APK门禁及负例。localhost网络契约若需显式NSC，先红后绿验证精确配置和实际APK，不能直接允许所有NSC。安装/检查官方API37镜像，真实执行系统/应用边界，保留环境失败。
- [x] 5. 重新核lint每项提示、inventory/catalog/许可、完整测试和独立审查。刷新当前说明与新源码快照；旧e6196fc/ed8685f不改写、不继承新版本验收。

## 验证入口

候选生成仅使用文档允许的 --write-locks/--write-verification-metadata sha256；正常复验使用 --dependency-verification strict。复用test-summary、audit-junit-discovery、check-dependencies、verify-packaged-notices、audit-release-apk和既有设备runner；新增行为故障先写可复现负例。

本计划的未勾选项仍为真实未完成，不用评审通过代替实际升级。

切片2验证：14 JVM模块387/0/0/0，App双变体各104，驱动APK编译与strict校验通过，lint双变体各10（版本9+target1）；日志phase1-core-strict.log/phase1-android-strict.log。候选diff独立审查见phase1-diff-review.json，无原摘要删改。

切片3/4验证：两模式strict构建/测试/许可，API30去扩展离线18、API37默认离线18/平台策略1/自动同步4/小屏矩阵12，原期限两锁场景各2，恢复before/after真实强杀，以及同一R8在API37本地/保护锁/独立备份、API30旧凭据界面保护锁通过。各自APK绑定与失败/诊断保留；无真实生物识别、公网SMTP、远端CI、商店签名或新独立解压构建声明。
