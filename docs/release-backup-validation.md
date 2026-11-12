# R8 应用锁下的独立备份验证

2026-11-12。本阶段对同一临时签名R8产品8a5237…增加真实SAF与独立文件解密校验；产品未修改或重建。完整流程终态以本阶段receipt/summary为准，当前host渲染native crash仍为未解决的验收问题，不因文件子步骤成功而关闭。

## 复现与隔离

独立UID驱动仅通过UI添加公开URI，配置SHA512/8位/45秒、分组Backup、账号别名与GitHub图标覆盖。应用锁经UI开启，真实系统PIN验证导出、文件窗口返回与冷进程。文件通过系统DocumentsUI保存，驱动再以自己的ACTION_OPEN_DOCUMENT取得用户授权单文件URI，核对显示名、有界读取密文并保存自己的测试副本；不读产品私有目录、不更改FLAG_SECURE、不加载产品hook。

导出后删除令牌，先见证撤销入口再等待原10秒窗口自然消失，force-stop后以新PID/PIN确认空库；覆盖错误密码、取消恢复预览、确认恢复、重复恢复不可提交，以及最终新PID/PIN/独立SHA512 OTP、分组/别名/图标/原始迁移URI参数。输入共9次PIN；本路径不是设备密钥失效后的新库选择恢复，也不涵盖公网账号。

Python独立读者使用hashlib/OpenSSL scrypt与cryptography49 AES-GCM，按公开XALE v1协议解析并解密实际文件，核对完整公开样本的非默认参数、组引用、原账号与别名、图标、无撤销/删除数据及错误密码控制。它没有调用生产BC或VaultCodec，也不读取本地私有密文；不将公共备份读者当作所有密钥/数据丢失恢复证明。AEAD接口见[PyCA官方文档](https://cryptography.io/en/latest/hazmat/primitives/aead/)。只处理本测试公开密码与文件，明文只在宿主内存中，不输出/写入明文。

独立环境通过官方PyPI HTTPS元数据首次固定轮子摘要（不是发布者身份认证），cryptography49.0.0/cffi2.1.0/pycparser3.0全部以only-binary和require-hashes安装到项目venv。此为开发校验依赖，不加入Android/后端运行依赖或随产品分发。Python至少3.11，CI固定3.12及setup-python提交；本地主机实际版本/两种OpenSSL版本见oracle-environment.json。

```powershell
python -m venv .tools/crypto-oracle
.tools/crypto-oracle/Scripts/python.exe -m pip --isolated install --disable-pip-version-check --no-cache-dir --index-url https://pypi.org/simple --only-binary=:all: --require-hashes -r scripts/requirements-crypto.txt
# 先按开发说明构建独立driver。下面只能指定无个人数据的专用xallor_模拟器。
.tools/crypto-oracle/Scripts/python.exe scripts/android_emulator_tests.py --avd xallor_api30_aosp --suite release-backup --app-apk deliverables/2026-11-12-release-transfer/xallor-local-release-0.1.0-dev.apk --gpu swiftshader --memory 2048 --cores 4 --reset-test-data --output evidence/new-release-backup
```

POSIX使用同venv的bin/python；本阶段只声称本机Windows执行，不把Linux代码路径或远端CI配置当实测。

## 保留的失败与范围

首轮d07c97…驱动在最终冷进程图标断言失败：Compose把GitHub值暴露为可点击图标节点的accessibility sibling，实际XML字段bounds[32,735][508,809]内有值[114,756][460,788]，不是产品图标丢失。改为实际值可见且被对应字段矩形包含，避免任意页面文本假通过。该轮导出446字节已用独立读者单独验证，文件级通过不追认整轮；原始JUnit/输入/文件/侧车保留。

补强驱动228ebf…第一次启动在2.19秒磁盘不足退出，零安装/零JUnit。仅删除已审计下载缓存：162个分块串接SHA及总长与保留完整镜像ZIP完全一致；4个安装ZIP所有payload分别匹配保留安装树108/139/314/492文件；另1个旧下载已损坏。逐文件核验工作区.tools绝对路径、普通非reparse文件、当前摘要/大小与独占打开后删167个缓存文件1389165192字节。未删安装树/镜像/AVD/源码/构建输出/证据，前后空间有宿主正常波动，不声称整个磁盘只有本任务写入。

随后host GPU轮在当前产品PID2489 RenderThread发生SIGABRT：`GL errors! ... SkiaOpenGLPipeline.cpp:127`，原始backtrace为libhwui swapBuffers/draw，模拟器日志另有Intel OpenGL Translator glPixelStorei 0x501。当前events为am_crash，持久DropBox中11-11旧SystemUI ANR不当成本轮。该轮健康拒绝且未完成恢复，不称环境已排除或产品已修；唯一根因未证明。软件渲染只是独立条件对照，不改变产品硬件加速、APK、驱动、RAM/4核或健康/业务期限；即使软件通过，host兼容性仍保留。Android官方支持的渲染配置见[模拟器说明](https://developer.android.com/studio/run/emulator-acceleration)。

## 软件渲染条件的限定通过

`software-renderer`终态通过：API30 AOSP、非root shell2000、2GiB请求内存/4核，日志实际为Google SwiftShader/OpenGL ES3（SwiftShader4.0.0.1）与SwiftShader Vulkan，不仅靠命令flag推断。产品仍为8a52374b…，驱动228ebfa3…；原始JUnit1项125.908秒、host142.86秒、含启动清理248.11秒。UID10132/10133，原PID2265→删除后冷PID2444→恢复后冷PID2557，9次系统PIN输入。实际导出文件SHA256为15c6a231f01ad92bb7f00cb0cc161211375eca772a8e04a6ecd1c912ab4656c7，自动独立解密/错误密码控制与所有非默认字段核对通过。

真实备份文件删除、测试生产安装卸载、PIN移除/原disabled=true回读恢复、自有AVD和隔离ADB退出、未修改宿主共享设置均通过。应用锁ON下SAF回调/解锁/恢复的外部行为已在此配置验收，但不读取/比较生产私有库字节；恢复token因删除历史可能重映射ID，不声称原ID保持。

两次driver构建1分42秒/1分22秒。固定环境全工程159项中158通过/1项symlink权限跳过，含6项独立读者/门禁反例；不把同OpenSSL生成的UT当生产互操作，互操作依据是上述真实R8导出文件。CI安装器/新release-backup/上传与core全脚本依赖均接通，三份workflow actionlint通过，未执行远端CI。当前新driver的其他两release-suite、App/JVM后端/全设备矩阵未重跑，不继承旧driver结果。产品/依赖图与R8未重建。

原始证据在 `evidence/release-backup-2026-11-12/`，initial/final-inputs为各轮前快照，终态按具名receipt/summary区分；首轮图标失败220.34秒、磁盘零测试失败2.19秒、host native crash拒绝189.84秒与软件配置通过均保留。CI初始pip plain YAML命令中的冒号触发解析失败，已改block scalar后actionlint通过；初始日志与旧输入保留。有限独立只读核对不是安全认证。

**未关闭P2：host渲染的产品进程native crash。** 软件通过不能证明host/Intel转换层或产品代码已修复、不能继承真机/其他GPU/高版本通过。公网账号/SMTP按用户要求暂缓，无真机，API35未接受；完整T03、密钥失效恢复/云端组合及产品目标均不宣称完成。
