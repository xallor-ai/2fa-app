# 自动同步职责治理（3f34b5b，2026-11-17）

范围为现有Android账号/自动同步治理，保留E2EE、持久队列、明确冲突/清云流程和唯一解锁会话；不增加平台客户端或服务端明文OTP能力。本条实现已提交，独立设备验收已限定通过，整个治理Goal仍active。

## 职责与不变量

- AutoSyncCoordinator拥有job、运行/发布阶段、wake、退避和同步epoch；先登记lazy job再启动。starting/changed/publish同步重入只合并wake，旧任务结束不能清新任务；UI回调仍在owner dispatcher。
- AccountSyncCycle拥有一轮IO编排，在前后台共享operations Mutex内才构造工作会话并重读账号文件，处理本地绑定、pending cloud操作和SyncRunner。失败也在finally采集journal修订差异，通知宿主刷新；取消重抛，不发布旧结果。
- 原AccountController.Worker真实实现共用AutoSyncAccountSession，refresh/save/origin/call/journal保护只有一份。runner使用独立copyOwned根钥，刷新替换工作记录不会关闭它；stop仅关闭后台call/journal，invalidate仍关闭两类资源。
- 未登录/同步关闭仍允许本地解绑/关闭绑定，不为此请求网络。vaultReady、ready/busy、hold和管理页门禁保留；reset/reauth/cloudPending停止自动调度，错误保留原pending UI。

## 已复现与验证

1. 原策略抽取改变首次失败10秒为5秒，并在failed+wake时漏记失败。scheduler两项负例先失败，修复后恢复10/20秒至300秒、成功reset、stop不reset。
2. 回调重入测试最初仅断言Unconfined下最终顺序，未复现窗口；增强为回调中不得提前capture新工作后稳定失败。dispatching门禁修复后通过；原不足日志保留，不冒充精确线程竞态复现。
3. terminal failure停止重试时也要先推进失败历史，再由repeat决定是否安排下一轮；新负例失败后修复，显式唤醒的下一次失败按20秒等待。
4. 新定向测试15项：Coordinator8、Cycle3、Scheduler4，覆盖已取消scope、睡眠唤醒、运行中wake合并、迟到finally、owner线程通知、真实journal变更后错误和共享Mutex分配门禁。Cycle测试使用真实临时文件，受控会话不冒充后端E2E。

主线程最终App debug/release各104项、失败/错误/跳过0；Debug/androidTest和deviceHarnessClasspath构建成功，3m1s、132任务13执行。工程264项中263通过/1权限跳过；仓库和workflow/actionlint静态检查通过。原始日志在 `evidence/local/governance-sync-2026-11-17/`，包含scheduler-red、reentry-capture-red、terminal-retry-red和最终构建，不能用后续绿色覆盖。

独立窗口已只读复核实际接线，未见新的确认P0–P2；这不是完整安全审计。be4334b候选已严格串行复跑四轮：auto-sync-02 4项/flow92.73s/receipt186.86s，account-ui-02 4项/66.16s/157.81s，architecture-02 3项/14.42s/130.11s，lock-sync-02 1项/65.92s/136.36s。全部exit0、0失败，真实后端/refresh/冷进程/PIN、系统健康、OwnedProcessTree、host前后和私有ADB清理均通过。完整receipt与SHA绑定见 `evidence/local/governance-sync-2026-11-17/independent-four-suite-summary.json`。旧auto-sync-01的外部目录permission拒绝/native0仍原样保留，不被新候选覆盖。

产品SHA：`12cfad39c5522ddec13065d15003ee9f1bc62ccee0742113f802b1cd8ea0c1ca`；androidTest SHA：`5ab5aeda0f9681352830121e278d2c4434d129ee83b86bd19a537ed17e7db640`。不能继承896de5b或11-16旧包的设备结果；本轮未构建新R8正式验收包，远端CI/公网/真机/高OS保持原边界。
