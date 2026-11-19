# 原生页面布局与可访问性验收

使用正式 `MainActivity` 和已安装 debug APK；Android `wm` 宽度、`font_scale` 与夜间模式真实生效，由应用资源配置再次断言。不是 Compose Preview、HTML 或截图缩放。`LayoutMatrixTest` 通过正式 ViewModel/加密库建立公开确定性夹具，这部分只用于布局准备，不替代手动添加与后端 E2E。

## 矩阵和检查

- 宽度360、390、412dp，高度480、800dp；字体比例1.0、2.0；浅色、深色，共24项。实际资源/内容高度另记，不把系统栏当作可用内容。
- 空首页保留搜索和系统分组；两条不同位数的令牌，包含长服务名/账号名、8 位验证码和最长允许周期。
- 使用 Android 实际文字排版结果和节点边界检查验证码单行/无溢出、身份文字最小可读空间、互不重叠；合理的长名称省略允许，不能把名称挤到零宽。
- 导航有选中语义、Tab 角色和至少 48dp 的可点击高度；名称区提供编辑动作，验证码提供复制动作，卡片保留编辑/删除自定义无障碍操作。
- 详情页顶部和操作区、等宽等高且可增长的保存/删除按钮、列表滚动时固定搜索、设置末项不被悬浮导航覆盖、长分组及编辑页文字。
- 截图仅在专用 debug 包内对公开夹具临时解除安全标志，随后恢复。真实 TalkBack 遍历/朗读、色彩对比、全部页面、横屏、键盘、1000 条性能需要独立验收，不能由语义检查代替。

## 实现原则

令牌卡片按字体测量、计时数字长度及可用宽度决定是否横排。普通字号空间足够时保留单行卡片；放大文字或空间不足时将验证码/倒计时移至下一行，不压缩字体或品牌图标。倒计时圈随真实数字所需空间增大，支持 86400 秒周期。装饰性品牌/字母标识固定尺寸，不单独加入朗读顺序；账号文字随系统字号缩放。

详情操作按钮共享行高，允许文字换行后增长，同时保持等宽等高。分组按钮以最小高度替代固定高度。底部胶囊通过颜色显示当前位置，并提供相应语义，不增加整条底部遮罩。

## 复现

```powershell
. ./scripts/dev.ps1
./gradlew.bat --max-workers=1 --no-parallel :app:assembleDebug :app:assembleDebugAndroidTest :app:testDebugUnitTest :app:lintDebug
./gradlew.bat --stop
python scripts/android_emulator_tests.py --avd xallor_api30_aosp --suite layout --reset-test-data --output evidence/local/ui-matrix
```

单项排查可加 `--layout-case 360-light-2.0`；仅首页定位加 `--layout-scope home`。每种高度默认跑完整12项，完整矩阵需两种高度；加 `--layout-height 480` 检查短屏，不以单项替代。脚本记录每项配置、测试日志、报告、截图及设备/主机摘要，禁止运行中更换 APK。出现系统 ANR/crash 停止后续矩阵。

结束后恢复原窗口大小/密度/字号/夜间模式并 force-stop 测试应用。Android 可能把原先缺省的 `font_scale=null` 规范化为 `1.0`；回执同时记录原始值、最终值、有效配置恢复及逐字相同状态，不掩盖该差异。外层脚本只清理自己创建的模拟器和独立 ADB。所有命令需显式授权重置专用 debug 测试数据，拒绝真机。

## 当前证据

2026-11-03 基线正式 APK `6e95885d387454863cb3b082113ffa10f7b46fbd75ac264f104cb723a7ee1f9d` 在 360dp/200% 字号下失败：身份可读宽度仅 22/54px、验证码文字布局溢出、导航无选中/Tab 语义且节点高度不足 48dp。截图可见名称严重省略和计时文字裁切。系统健康和自有进程清理通过；原始 `null` 字号被系统规范化为 1.0，旧检查把恢复判失败，证据保留在 `evidence/ui-layout-2026-11-03/baseline`。

自适应 APK `35f860f4a27544d342beda5d6232082590653d96f526ff807b641bb74e85e623` 的最终 12 项完整页面矩阵已通过，AVD 总 331.89 秒，系统健康/非 root/原配置恢复/自有进程清理通过。App UT 33/33、lint 0 错误/16 警告；最终测试 APK `d435a6cc385431c19af5d56db4a5a67565264f1b9fd3105748ceae15a5b44902`。96 份设备产物摘要与 24 组验证码排版观察核对通过；完整记录及检查器修订见 `../evidence/ui-layout-2026-11-03/README.md`（外部历史证据目录）。本地功能回归单独记录，不能由布局矩阵替代。

检查器保留 `hasVisualOverflow` 作为诊断，不将其作为唯一拒绝条件：Compose 1.9.4 的字符串语义按父 max constraints 重建段落，可能出现 Text 宽 96px、实际文字行右界 94.8px、段落宽 276px 的正常情况。正式判定使用每行文字边界、完整字符、是否省略、单行要求及可见高度，容差最多 1 个物理像素。设置末项通过真实滑动利用预留底部空间再验证可达；保留原失败报告，不重写成通过。


## 2026-11-12登录与迁移弹层补充

旧f46142…产品在360dp/200%/480dp显示下，二维码节点初始窗口边界为y381..480（99px，目标240px），实际截图二维码被截断且无法解码。现直接展开迁移Sheet，不改变URI、复制或关闭处理；[Android半展开机制](https://developer.android.com/develop/ui/compose/components/bottom-sheets-partial)说明了skipPartiallyExpanded的含义。该修改取消半展开停靠位置，返回/外部点击关闭仍保留。

同一对修复APK在480/800两组各12项全部通过（总296.14/350.98秒），每项12页截图包括密码登录、验证码登录、注册、迁移QR/URI。首次完整二维码必须从实际UiDevice PNG解码为原URI，不能用源Bitmap或仅“节点存在”替代；URI复制原位状态及返回也经过实际界面。账号页不提交登录/注册、不发送验证码，BuildConfig账号origin必须为空。公开夹具每case先由host pmclear，并在BeforeClass确认专用debug、显式fresh-reset参数、noBackup无已有数据。

弹层使用独立窗口并默认继承安全旗，参见[官方属性](https://developer.android.com/reference/kotlin/androidx/compose/material3/ModalBottomSheetProperties)。仅测试公共夹具期间在打开Sheet前暂时清主窗口安全旗，结束时关闭Sheet并精确恢复原旗；正式MainActivity仍保持FLAG_SECURE。最早截图准备失败保留。弱检查曾通过但只证明部分可见，强检查旧产品确实失败，不能用弱记录覆盖失败。

矩阵执行后才抽取host证据校验器并增加拒绝旧schema/缺截图/缺解码/缺旗恢复/错配置/伪JUnit等单测；新校验器对原24项数据复算通过，不称作24项重跑。新CI高度矩阵已配置并语法检查，未远端执行。证据 `evidence/ui-form-short-2026-11-12/`；未验证横屏、全部其他页面、实际TalkBack、物理扫码、真机与公网账号功能。用户已有公网/SMTP环境但要求暂缓测试，暂无真机，继续模拟器。

同一Debug产品6c65f9…/测试060281…另通过真实UI复制流程1项及冷启动（总85.72秒），含实际720px PNG与原URI一致、跨周期旧回调、删除撤销；provider跨UID/SIGKILL/原30秒截止3项另通过（总88.83秒）。它们分别记账，不将矩阵中的截图解码冒充PNG复制或物理扫码。App65、工程122、最终lint及CI语法通过；完整本地17项/系统认证/后台账号/新release未在本轮重跑。
