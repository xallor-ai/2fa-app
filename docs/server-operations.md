# 后端备份调度与恢复演练

运维入口为分发包 `ops/server-backup.py`，依赖Python3.11+与JDK17。它直接以argv启动分发包lib内的生产ServerMain维护命令，避免Windows batch参数再经shell解释；不启动HTTP管理接口，不向SMTP发请求。

## 备份集合

由操作员先创建受服务账号ACL/权限保护的本地空目录；文件应置于加密卷或由既有加密备份系统保护。本脚本不加密数据库、不检查ACL、不备份服务端秘密。秘密需另外安全备份，与数据库匹配，不能仅保存数据库或把秘密放进公开归档。受保护目录不得由其他操作者并发改写；脚本不是恶意本地管理员隔离边界。

```powershell
python ops/server-backup.py init --database C:/Xallor/runtime/xallor.db --directory D:/XallorBackups
python ops/server-backup.py backup --database C:/Xallor/runtime/xallor.db --secret-file C:/Xallor/runtime/server.secret --distribution C:/Xallor/server --java-home C:/Java/jdk-17 --directory D:/XallorBackups --keep 14
python ops/server-backup.py verify --directory D:/XallorBackups
```

init只接受空目录并绑定规范化源数据库路径；重复初始化不覆盖，并通过独占发布防止并发覆盖。其余操作持跨进程非阻塞集合锁。backup使用既有SQLite VACUUM INTO维护命令，成功后再次只读核对quick_check/外键/schema，记录数据库字节数/SHA256与全部分发JAR摘要，刷新并独占发布完成清单。摘要用于完整性和输入关联，不是签名、来源认证或秘密扫描。

不指定keep时不删除任何备份。指定正数后，先校验全部受管清单/数据库，才移除超出数量的已完成对；即使时钟回退也保留本次新备份。未知文件、未发布清单的数据库和.pending文件不自动删除。发现摘要错误、外来清单、路径或链接异常即拒绝保留清理；新备份已发布但保留失败时，输出backupCommitted=true、passed=false并退出1，调度器必须告警。

保留操作先移除旧完成清单再删旧库；中断可能留下孤立数据库，需人工核对后处理，不能计为有效完成备份。不要把.snapshot临时库或孤立库自动恢复。目录与元数据硬链接发布需要本地文件系统支持；SQLite共享网络盘、多节点及恶意目录并发更换不在支持范围。

## 定时入口

调度同一个backup命令即可，每次生成新UUID，重叠执行被集合锁拒绝，不并发清理。调度器需保存退出码并对非零告警，检查最近一次完成清单时间及verify；仅有“任务已启动”不能表示备份成功。使用有读取原库/秘密及写入备份目录权限的专用服务账号，不把秘密内容写入任务参数。

Windows可由部署方通过任务计划程序每天03:00启动绝对路径Python，并将上述backup命令作为参数、工作目录设为分发根目录，禁用重叠实例。Linux可由部署方用systemd timer/cron执行同一绝对路径命令并限制运行账号。本文不安装任何宿主定时任务；调度、加密卷、保留期限和告警需由部署方批准并在目标主机实测。

## 恢复与升级

verify只检查完整性，不能替代恢复演练。先核对备份清单摘要，使用生产 `bin/server[.bat] --restore backup.db new-restored.db server.secret` 输出新文件；源、备份与运行中的库不覆盖。原会话、邮件码、注册grant、密码verifier会失效；用户重新邮箱登录后仍需解开原根钥并设置新密码。同步generation变化后需明确确认，不能复用旧授权。

在隔离端口启动恢复文件，核对health、账号密钥包/同步密文内容、旧凭据与旧同步授权拒绝。确认后由操作员在维护窗口停服切换数据库路径；失败回滚到停服前备份，不能自动用原始历史备份启动来绕过restore的凭据清理。

v1→v2由服务启动事务迁移；升级前先用旧版可读取的命令备份并记录旧分发包/JDK/库摘要。保留升级前文件；未知高版本必须拒绝。备份与SQLite一致性参考[官方VACUUM INTO说明](https://www.sqlite.org/lang_vacuum.html)，进程参数边界参考[Python subprocess说明](https://docs.python.org/3/library/subprocess.html#security-considerations)。文件刷新与进程测试不等于硬件断电、真实主机灾难或跨版本回滚验收。

## 2026-11-12 本地实际验证

Windows/JDK17真实分发包ops启动生产维护JVM，服务端通过CIO/SQLite与真实loopback SMTP注册公开夹具。源服务存活且读连接保留WAL时生成备份；源端继续改昵称/密文，保留2份策略删除旧完成对。用另存的checkpoint经生产--restore输出新库，独立主服务进程读到备份时的昵称/密钥包与非空同步密文，按原epoch/revision解密内容一致；旧access/refresh/邮件码/密码拒绝，邮件重新认证后需明确同意新sync generation，才可继续写。源服务旧邮件码/密码先成功且未过期，避免401本来就无效的假通过。错误32字节secret备份必须退出1、backupCommitted=false，keep=1也不能删已有2份。

另一项用当前版建库后移除sync表并设user_version=1的结构夹具，生产入口启动迁移后保留账号、会话与密钥包，可写新同步数据；升级前v1归档逐字节不变。没有执行历史v1发行二进制或跨版本回滚，不据此关闭这些部署条件。

当时完整 `server:test` 实际14类40项通过（无跳过），含新增2项过程测试40.297秒；构建与分发包5分9秒。全工程脚本148项中147项通过、1项因宿主无symlink创建权限跳过；真实两进程集合锁、保留数、时钟回退、坏清单/摘要/路径拒绝与不覆盖发布均实际执行。仅Windows路径与宿主实测，未把Linux代码分支算作已运行。CI既有server/test与Python发现入口包含这些测试，但远端未执行。

2026-11-16 后续完整 `:server:test` fresh run 为17类51项，0失败/错误/跳过，2分02秒，日志为 `evidence/server-test-2026-11-16.log`。它独立于以上11-12历史运维专项，不表示本轮重新执行了公网部署、调度器或邮件投递验收。

2026-11-16 post-UI fresh run 仍为17类51项、0失败/错误/跳过，2分36秒，日志为 `evidence/server-test-2026-11-16-post-ui/server-test-fixed.log`。本次先暴露工作树 `.tools` junction 导致运维 init 按设计拒绝链接祖先，修正 dev.ps1 使用非链接 `.task-temp` 后重跑通过；该修正只改变测试环境临时目录，不放宽运维路径安全校验。

失败保留：首轮策略测试10项记录9个错误（含清理错误）/1跳过，发现SQLite连接上下文不会关闭连接，已改显式closing；首轮Gradle CopySpec DSL失败50秒、零JVM测试，改为from(listOf(...))；随后Windows测试helper把classpath通配符当Path解析，两项在主服务启动前失败，改为classpath字符串。修正后两项先通过34.502秒，再补错误secret负向并随完整40项重跑通过，不借用旧通过覆盖新断言。

源码/运行输入、JUnit与有限独立只读复核存于 `evidence/server-operations-2026-11-12/`。独立审查不等于全仓无缺陷或安全认证；测试用公开密码/临时秘密与本地收件器，没有访问用户的公网SMTP环境。分发ops使用直接JVM，不以这些测试声称执行了bin脚本或OS定时器。进程测试与哈希不能证明任意崩溃/恶意目录并发替换/硬件断电。

公网部署、真实邮件投递、生产调度/告警、加密备份介质、秘密独立备份/轮换及目标主机灾难和真实版本回滚演练仍需授权与环境验证。本阶段不宣称T07或完整产品目标全部验收。
