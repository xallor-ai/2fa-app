# 原生服务图标

沿用已确认原型的 13 个服务：GitHub、Dropbox、Notion、Proton、GitLab、Cloudflare、Google、Figma、Linear、Discord、Bitwarden、Slack、AWS。此表是离线识别资源，不表示平台授权、合作或账号真实性。

`app/.../brands/ServiceIcons.kt` 管理固定 ID、名称和精确别名；`ServiceBrand` 统一首页、详情、选择器与云端列表的 32dp 图标，不统一染色、不添加底托，保留比例。GitHub/Notion 随深色资源切换黑白，AWS 使用上游浅色/深色版本，其他品牌保持原色。

- `iconId=null` 为自动，兼容旧值 `auto`。只匹配内置名称/明确域名别名，URL 只读 hostname；不按子串猜测，不访问网络。
- 显式 ID 优先于服务名，服务改名不改变选择。`letter` 强制首字符回退；未知 ID 保留数据并回退首字符，不擅自改绑或丢失未来版本数据。
- 手动添加、详情和云端编辑使用相同选择器；未保存或返回取消不写入保险库。图标 ID 继续由既有加密保险库/备份/同步模型承载；标准 `otpauth` 不含此字段。
- 模型发布的 `TokenRow` 现在携带 `iconId`，避免界面忽略已保存选择。原有不带图标参数的编辑接口继续保留现值。

## 资源与维护

`third-party/brand-assets/sources.json` 固定 14 个 SVG 的哈希（含 AWS 两版本），来源沿用 `outputs/图标来源.md`。4 个 Simple Icons 标志使用审核过的路径和颜色，9 个 SVGL 标志使用固定提交资源。

`scripts/android-brand-assets.py` 将适用的 SVG 转为居中、保留比例/多色/裁剪的 VectorDrawable，不联网。Google SVG 含 Android 矢量不支持的滤镜/渐变变换，`scripts/render-google-brand.cjs` 通过 Sharp/libvips 渲染透明 PNG，渲染器具体版本及输入/输出摘要在 `google-renderer.json`。这是素材格式转换，不是 AI 重绘。普通 Gradle 构建使用已提交资源，不安装 Node/Python 渲染依赖。

维护时通过 `NODE_PATH` 提供 Sharp（本次 0.35.5，完整原生库版本见记录），先运行 `node scripts/render-google-brand.cjs`，再运行 `python scripts/android-brand-assets.py`。资源变动需复核来源/视觉后更新输出摘要。Gradle 第三方材料任务检查输出清单中 16 个资源的路径和哈希，并打包 Simple Icons/CC0 与 SVGL/MIT 原文及转换说明；品牌商标使用审查仍是发布前独立事项。

2026-11-03 来源复核：4 个 Simple Icons 路径与已固定摘要的上游归档一致；10 份 SVGL 文件经 GitHub Contents API 对照固定提交，其中 6 份逐字节一致、4 份仅 CRLF/LF 换行不同，统一换行后内容一致。本地来源原始字节和摘要保持不变，原始比较与网络失败记录均保留。

## 验证范围

新增 3 项纯 JVM 规则测试：地域无关匹配、白名单/伪域名拒绝、显式/字母/未知选择。新增 Android 资源测试实际渲染 13 × 2 主题资源、检查透明边界、多色及黑白主题，同时读取两份来源的离线许可证。资源图集属于资源渲染证据，不等同完整界面主题/宽度验收。

`--suite brand` 在 API 30 AOSP 通过资源测试、真实手动添加/详情操作、进程恢复三项。页面用例覆盖选择、取消、自动/字母、改服务名保留选择、Activity 重建和真实 force-stop 后不同进程恢复；应用锁关闭。旧编辑接口在实际事务内保留当前图标，接口边界检查不混称普通用户 UI 操作。

独立 `--suite cloud-ui` 的 1 项真实 Compose → HTTP/CIO/SQLite 流程通过：云端图标选择经关闭/重新加载远端列表保留；同步关闭时云端编辑、删除、清空不改变本地令牌 ID、名称和图标。清云后旧会话被拒绝，重新认证仍需明确确认才恢复上传。它是单 Android 设备证据，不代表双设备、应用锁或进程终止同步验收。

App JVM 33 项通过，lint 0 错误/16 警告；2 项实际 Gradle 拒绝门禁通过并恢复原输入。实际 APK 95 条许可记录/10 份正文均核对通过。构建、设备测试包变化、回归失败与最终结果见 `../evidence/native-brands-2026-11-03/README.md`（外部历史证据目录）。资源图集与页面截图已查看；详情截图保留键盘和未保存草稿，不能证明完整表单视觉验收。完整宽度、字号、TalkBack、1000 条性能仍独立待验。

历史本地回归曾为 14/15：分组编辑用例滚动后保存按钮不可见。后续同一生产 APK、只加失败诊断的原顺序 15/15 通过；新增真实 IME 前置条件的常规本地 15/15、保留旧顺序的立即模式分组 1/1 及各自冷启动也通过。测试未移除可见性/业务断言或重试点击。历史失败唯一原因仍未被现场证明，立即模式继续作为必需 CI 检查；本轮结果不等于完整 UI/输入法边界验收。见 `../evidence/detail-viewport-2026-11-03/README.md`（外部历史证据目录）。
