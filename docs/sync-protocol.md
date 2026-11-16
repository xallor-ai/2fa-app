# 加密快照同步协议与服务端事务

实施边界：共享协议、生产 HTTP 客户端、真实 SQLite 存储及接口，以及客户端三方合并核心、持久队列、原子记录和[有界同步执行器](sync-runner.md)已经实现；Android 本地存储及旧库迁移已接入。[Android 自动调度](android-auto-sync.md)、[冲突 UI](android-conflicts.md)和[云端副本管理](android-cloud-copies.md)已接通，云端编辑/删除/清空的 management-12 API30 限定验收已通过；双 Android 恢复也有 API30 限定证据，但不覆盖完整系统锁、进程终止、高版本和真机矩阵。服务接口测试与原生自动同步设备证据分别记录。合并和快照格式见[客户端同步合并](sync-merge.md)，存储边界见[持久队列](sync-journal.md)。

## 身份与版本

服务器从 bearer 会话取得账号及 vault scope，不接受客户端指定别人的账号。`SyncVersion` 包含随机 UUID `generation`、正整数 `epoch`、非负 `revision`。

- epoch 是云库的加密时代，清除云副本时递增；写入在同一 epoch 下递增 revision。
- generation 是同步授权代次，清云和运维恢复时都会随机更换。它防止旧请求继续提交，不是加密密钥。
- 客户端用 `AccountVaultKey.sealSnapshot` 加密拟提交的下一个 revision，AAD 绑定账号/vault/epoch/revision。服务器只保存密文，不接触令牌名、分组、种子或根钥。
- 每个会话族建立时绑定当时的 generation；refresh 保留该绑定，不等同于重新认证。清云后旧会话即使知道新 generation，也不能重新授权同步。必须密码/邮箱重新认证创建新会话族，再由客户端明确确认重建。

## 接口

| 方法 / 路径 | 行为与约束 |
|---|---|
| GET `/v1/sync/head` | 返回 scope、版本、enabled、requiresConfirmation，不读取完整快照供轮询 |
| GET `/v1/sync/snapshot` | 要求会话族代次匹配；返回同一事务观察到的 head 与密文；revision=0 时密文为 null |
| POST `/v1/sync/authorize` | 提交 generation、epoch、管理证明、recreate；要求近 10 分钟重新认证、根钥管理证明及会话族代次匹配 |
| PUT `/v1/sync/snapshot` | 提交 expected 版本、UUID operationId、密文；要求该会话族有当前代次授权，原子 CAS、写密文并保存回执 |
| POST `/v1/sync/clear` | 提交 expected 版本、operationId 和管理证明；要求近期认证、版本和会话族匹配，原子清空密文/回执/同步授权、递增 epoch、更换 generation |

普通账号/授权/清除请求保持 16 KiB 上限。仅快照 PUT 与 GET 使用 12 MiB JSON 上限，密文最大为 8 MiB 明文加 58 字节信封。只接受规范、无填充的 URL-safe Base64；解析大小有界，变更请求仍禁止 HTTP 隐式重试。服务进程最多同时执行 2 个大快照请求，额外请求返回 `busy`。这是资源界限，不是压力测试结果。

## 幂等与并发

同账号同 operationId 的规范请求摘要一致时，返回原回执；不同内容返回 `idempotency_conflict`。回执与密文在一个 SQLite IMMEDIATE 事务提交。最多保留每账号最近 256 条回执；已淘汰请求因旧 CAS revision/epoch 无法再次执行，客户端应重新获取状态协调，而非假定仍能收到旧回执。

两个不同变更基于同一版本写入，只能有一个提交，另一个得到 `revision_conflict`。客户端应拉取最新密文，解密后按共同基线做三方合并；不同条目可合并，同条目冲突必须保留双方。服务端不做整库最后写入胜出。`core:sync` 已实现合并与显式选择模型及无冲突时的执行器自动协调，Android 调度和持久化冲突 UI 已接通并有独立设备测试。

清除后 `enabled=false`、`requiresConfirmation=true`、revision=0，旧自动请求得到 `sync_epoch_conflict` 或 `sync_reauthentication_required`；旧会话只能读取 head 了解代次变更，不能继续下载新快照。新会话传 `recreate=false` 仍被拒绝。明确确认后传 `recreate=true` 才能重新授权；此操作不删除本地令牌。关闭同步偏好本身不调用清除接口。清除请求的同内容幂等重试可返回原回执，不再次修改云库。

原生恢复流程由 `ResetRecovery` 持久化预览门控。重新认证仅恢复会话，明确确认才重新核对云状态并授权、提交本地确认；服务端接受授权但本地确认中断时仍保留门控。手动云操作由独立加密记录保存，重试与放弃都在真实云端页处理；新会话对未发送请求的补授权只允许相同现存版本，不隐式 recreate。详见 [Android 云端副本](android-cloud-copies.md)。

清除针对当前可访问的云快照，不承诺物理擦除数据库旧页、WAL 或独立运维备份。备份保留/销毁策略仍需在部署阶段落实。幂等回执代表该次操作已提交，并不保证它仍是服务器最新状态；客户端不得用晚到回执覆盖后来观察到的代次或版本。

## 数据库迁移与恢复

Schema 2 增加 `sync_vaults`、`sync_families`、`sync_authorizations`、`sync_receipts`。Schema 1 在单事务中升级，保留账号及会话，已有会话绑定初始 generation；未知版本仍拒绝。新账号在创建首个会话时建立空云库记录。

运维 `--restore` 继续撤销会话/邮箱码/grant 和历史密码 verifier，还会更换所有云库 generation、删除同步授权及回执、标记需要明确恢复确认。保留快照原 epoch/revision，因服务器没有根钥，不能改写其 AAD 或重新加密。恢复后的用户先重新验证邮箱、用原密码/恢复钥解密，再明确确认恢复同步。

恢复可能返回历史数据，这是恢复所选备份的含义；客户端必须处理 generation 变化及本地更高版本，不能直接当作最新数据覆盖。新的 generation 不是抵御恶意服务器重放历史密文的密码学证明，首次新设备也不能凭它证明快照全局最新。

## 真实验证与剩余范围

`SyncIntegrationTest` 使用真实 CIO socket、两个共享生产客户端、SQLite 和 SMTP 注册账号。覆盖两个并发写者、重复重试、跨账号隔离、大于原 16 KiB 限额的加密快照、数据库关闭重开、清云/重新认证、恢复后代次变更与原密文可解密。另用真实 SQL trigger 注入回执插入失败，验证密文/版本/授权事务回滚；257 次写入验证回执上限与淘汰后旧 CAS 不能重放。

协议与网络边界 UT 分别检查格式、大小、身份/版本/operationId 绑定；这些响应夹具不算业务 E2E。Android 专用入口为 `python scripts/android-account-http-tests.py --serial emulator-5554 --sync --output evidence/local/android-sync-http`，测试范围限定生产网络及 ART 加密到真实本机后端，执行结果见实施记录。

账号/队列绑定、串行 refresh、进程内自动调度和网络取消已接通。云副本 UI 的列表、编辑、删除、清空使用独立加密暂存记录；关闭同步时云端条目修改不改本地，开启时参加正常合并；整库清空保留本地且要求重新认证和明确重建。剩余范围：删除传播与系统锁组合设备验证、进程终止恢复、真正双设备及服务器独立进程重启同步验证、真实 TLS/压力/故障部署演练。单 Android 与 HTTP 对端联调不替代完整双设备验收。CI 配置不是远端执行证明。
