# Lint逐项评审与当前处置（2026-11-19）

11-24 对原依赖锁的重新检测结果见[当前工程状态](current-state.md)。

## 11-19 冻结结论

前轮18条记录和下方处置表是历史基线，不代表当前处置。随后已实际升级剩余14条提示：Compose BOM、Activity、Lifecycle、CameraX、ZXing、UIAutomator、JUnit6和target SDK37，并修复了Compose测试工厂弃用及Android17 Espresso输入注入兼容性。当前Debug/Release lint均为0错误、0警告；严格锁、校验摘要、许可、R8清单和API30/API37定向回归见[依赖与目标平台升级](dependency-target-upgrade-2026-11-18.md)。

本文件保留旧报告用于追溯，不能再把“保留target36”“接受固定版本”或“lint仍有14条”当作当前事实。

本轮处理源码建议并核实版本/SDK提示，不全局关闭lint、不建立隐藏全部警告的baseline。下表对原Debug/Release各18条相同提示逐项记账，保留原报告；版本推荐值是当时冻结lint报告的观测。

## 处置表

| 序号 | 原规则及位置 | 处置 | 理由与复验边界 |
|---|---|---|---|
| 1 | `OldTargetApi`（前轮原始值） `app/build.gradle.kts:13` | 历史记录：当时为target36 | 该行保留前轮判断；当前target37及Android17策略已由后续维护验证，见本文顶部和升级记录。 |
| 2 | `GradleDependency` `app/build.gradle.kts:54` | 接受固定依赖基线，提示保留 | 运行与instrumentation使用相同BOM；升级同时改变多个间接依赖，必须同步锁、许可与UI/IME/字号回归。触发：具体修复需求或Compose整体升级。 原报告：A newer version of androidx.compose:compose-bom than 2025.10.01 is available: 2026.09.00 |
| 3 | `GradleDependency` `app/build.gradle.kts:55` | 接受固定依赖基线，提示保留 | 保持已验证认证/相机/SAF结果生命周期与当前AGP/Kotlin组合。触发：Activity具体修复需求或Android兼容升级。 原报告：A newer version of androidx.activity:activity-compose than 1.11.0 is available: 1.13.0 |
| 4 | `GradleDependency` `app/build.gradle.kts:56` | 接受固定依赖基线，提示保留 | Lifecycle三组件保持同版本，关系到锁定、取消与前后台语义；现有系统认证/冷进程基线已验证。触发：具体修复需求或同族组件统一升级。 原报告：A newer version of androidx.lifecycle:lifecycle-viewmodel-compose than 2.9.4 is available: 2.11.0 |
| 5 | `GradleDependency` `app/build.gradle.kts:57` | 接受固定依赖基线，提示保留 | Lifecycle三组件保持同版本，关系到锁定、取消与前后台语义；现有系统认证/冷进程基线已验证。触发：具体修复需求或同族组件统一升级。 原报告：A newer version of androidx.lifecycle:lifecycle-runtime-compose than 2.9.4 is available: 2.11.0 |
| 6 | `GradleDependency` `app/build.gradle.kts:58` | 接受固定依赖基线，提示保留 | Lifecycle三组件保持同版本，关系到锁定、取消与前后台语义；现有系统认证/冷进程基线已验证。触发：具体修复需求或同族组件统一升级。 原报告：A newer version of androidx.lifecycle:lifecycle-process than 2.9.4 is available: 2.11.0 |
| 7 | `GradleDependency` `app/build.gradle.kts:63` | 接受固定依赖基线，提示保留 | CameraX三组件保持同版本及现有许可/锁清单；需同步审阅相机生命周期与设备回归。触发：实际相机兼容问题、安全修复或CameraX整体升级窗口。 原报告：A newer version of androidx.camera:camera-camera2 than 1.5.3 is available: 1.6.2 |
| 8 | `GradleDependency` `app/build.gradle.kts:64` | 接受固定依赖基线，提示保留 | CameraX三组件保持同版本及现有许可/锁清单；需同步审阅相机生命周期与设备回归。触发：实际相机兼容问题、安全修复或CameraX整体升级窗口。 原报告：A newer version of androidx.camera:camera-lifecycle than 1.5.3 is available: 1.6.2 |
| 9 | `GradleDependency` `app/build.gradle.kts:65` | 接受固定依赖基线，提示保留 | CameraX三组件保持同版本及现有许可/锁清单；需同步审阅相机生命周期与设备回归。触发：实际相机兼容问题、安全修复或CameraX整体升级窗口。 原报告：A newer version of androidx.camera:camera-view than 1.5.3 is available: 1.6.2 |
| 10 | `GradleDependency` `app/build.gradle.kts:69` | 接受固定依赖基线，提示保留 | 运行与instrumentation使用相同BOM；升级同时改变多个间接依赖，必须同步锁、许可与UI/IME/字号回归。触发：具体修复需求或Compose整体升级。 原报告：A newer version of androidx.compose:compose-bom than 2025.10.01 is available: 2026.09.00 |
| 11 | `GradleDependency` `app/build.gradle.kts:73` | 接受固定依赖基线，提示保留 | 仅instrumentation依赖，保留已验收驱动与设备定位语义；升级需复验等待/手势/系统界面，不属于生产缺陷修复。触发：设备驱动迁移。 原报告：A newer version of androidx.test.uiautomator:uiautomator than 2.3.0 is available: 2.4.1 |
| 12 | `NewerVersionAvailable` `app/build.gradle.kts:62` | 接受固定依赖基线，提示保留 | ZXing参与密钥URI/迁移二维码处理；变更需验证编码容量、解析与依赖来源/许可，不以存在更新版本推定当前版本有缺陷。触发：已确认问题、安全修复或解码升级窗口。 原报告：A newer version of com.google.zxing:core than 3.5.3 is available: 3.5.4 |
| 13 | `NewerVersionAvailable` `app/build.gradle.kts:67` | 接受固定依赖基线，提示保留 | Jupiter5/Platform1是全项目已验证且严格锁定的测试引擎配对；JUnit6是单独迁移，不是修正一个版本号。触发：统一测试引擎升级窗口或已证实的兼容/安全修复。 原报告：A newer version of org.junit.jupiter:junit-jupiter than 5.11.4 is available: 6.1.3 |
| 14 | `NewerVersionAvailable` `app/build.gradle.kts:68` | 接受固定依赖基线，提示保留 | Jupiter5/Platform1是全项目已验证且严格锁定的测试引擎配对；JUnit6是单独迁移，不是修正一个版本号。触发：统一测试引擎升级窗口或已证实的兼容/安全修复。 原报告：A newer version of org.junit.platform:junit-platform-launcher than 1.11.4 is available: 6.1.3 |
| 15 | `ModifierParameter` `app/src/main/java/com/xallor/app/brands/ServiceBrand.kt:20` | 源码修复 | modifier调整为首个可选参数，所有iconId实参改用具名参数，保持原图标选择与几何。 |
| 16 | `UseKtx` `app/src/main/java/com/xallor/app/about/AboutAndroid.kt:24` | 源码修复 | 此处Uri.parse改String.toUri，复用已锁定的core-ktx；不改URI、Intent动作或异常处理。 |
| 17 | `UseKtx` `app/src/main/java/com/xallor/app/ImportScreens.kt:67` | 源码修复 | 此处Uri.parse改String.toUri，复用已锁定的core-ktx；不改URI、Intent动作或异常处理。 |
| 18 | `UseKtx` `app/src/main/java/com/xallor/app/clipboard/SensitiveClipboard.kt:23` | 局部有依据例外 | ClipboardLifetime.establish必须观察commit()的Boolean，KTX edit(commit=true)返回Unit。仅owner函数SuppressLint(UseKtx)并说明原因；保留失败commit即拒绝发布的现有UT，不隐藏其他UseKtx。 |

## 11-18 原始评审范围

13条版本提示和1条target提示是前轮固定基线的明确接受决定；后续维护已按本文件顶部的当前结论完成升级。历史决定不覆盖当前结果，也不构成漏洞审计。

四条源码建议中的三个已改写；剩余commit结果检查为局部语义例外。原归档ed8685f及原18警告报告不改写，维护后源码与该冻结归档分别记账。下方构建数字属于历史维护阶段：当时lint各0错误/14条版本或target提示；后续升级记录已证明当前Debug/Release为0错误0警告。原始日志和独立审查目录仍保留供追溯。

## 核实来源

- [当前Play目标API要求](https://support.google.com/googleplay/android-developer/answer/11926878)：当前提交要求API36或以上。
- [Android17目标行为变化](https://developer.android.com/about/versions/17/behavior-changes-17)：提高target会激活行为变化。
- [Android依赖升级策略](https://developer.android.com/build/version-upgrade-strategies)：需要评估依赖联动并验证升级。
- [JUnit6升级说明](https://github.com/junit-team/junit-framework/wiki/Upgrading-to-JUnit-6.0)：测试框架整体迁移边界。
- [SharedPreferences KTX API](https://developer.android.com/reference/kotlin/androidx/core/content/package-summary)：edit返回Unit；源码布尔返回契约见ClipboardLifetime.establish。
