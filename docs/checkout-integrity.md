# Git checkout 与已审阅字节一致性

2026-11-15。新管理工作树在Windows的 `core.autocrlf=true` 下，15个生成品牌XML与20份许可文本产生不同换行字节。原R8构建4分30秒后被 `generateReleaseThirdPartyNotices` 的原始SHA256门禁拒绝，没有跳过门禁或改期望哈希。

审计区分两类：生成XML应是转换器写出的LF；上游SVG与许可快照的哈希覆盖原始字节，不能一律“规范化”。14份上游快照中四份原本含CRLF，旧Git文本转换已将其对象变成LF。原工作区的副本仍逐个匹配已审阅源摘要，因此可据此恢复正确字节。

`.gitattributes` 现对项目XML/SVG明确LF，并对 `third-party/brand-assets/sources/*` 与 `third-party/texts/*.txt` 禁止文本转换。生成资源16份、上游14份、许可20份的既有原始字节摘要全部通过，任何目录期望值均未修改。图形路径、颜色及许可内容没有更改。

真实临时Git仓库用 `core.autocrlf=true` 提交并checkout-index到新目录，先观察XML哈希失败，再观察原始CRLF SVG及CRLF许可失败；最终同时保留生成LF、上游LF/CRLF、许可原始字节。该回归不只是检查属性字符串。旧源码ZIP验证保留了工作区字节，未覆盖这个首次Git checkout问题。

修复后相同HTTPS账号配置的R8构建3分40秒成功，debug/release各69项；实际APK与91依赖/10许可文本检查通过。工具/JDK/SDK/下载缓存仍复用同宿主，不能称新机器构建。原失败、逐文件比较和字节恢复来源在 `evidence/r8-account-network-2026-11-14/checkout-*.json`、`vendor-byte-restoration.json` 及具名红绿日志。
