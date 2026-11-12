# 本地 Cursor CLI 派发

2026-11-03 已验证。桌面版 `cursor.cmd` 的帮助不能作为 Agent CLI 是否可用的判断依据。

## 本机入口

- 标准 Agent CLI：`C:\Users\andy.wang\AppData\Local\cursor-agent\agent.cmd`。
- 本轮验证版本：`2026.10.22-27dcf5f`，`status` 确认已有账号登录有效，无需重新登录。
- 另发现桌面扩展保存同版 CLI：`C:\Users\andy.wang\AppData\Roaming\Cursor\User\globalStorage\anysphere.cursor-agent-worker\agent-cli\.local\share\cursor-agent\versions\2026.10.22-27dcf5f\cursor-agent.cmd`。该目录由扩展管理，不作为固定长期接口。
- 本轮从官方 Windows 安装源补齐标准目录入口；跳过安装脚本会删除已有安装根目录的初始化步骤，保留原有日志；未修改用户 PATH，使用绝对路径。

## 调用方式

PowerShell 中可直接执行，无需桌面输入或 WSL：

```powershell
& 'C:\Users\andy.wang\AppData\Local\cursor-agent\agent.cmd' --version
& 'C:\Users\andy.wang\AppData\Local\cursor-agent\agent.cmd' status
& 'C:\Users\andy.wang\AppData\Local\cursor-agent\agent.cmd' --print --force --trust --workspace 'C:\Users\andy.wang\Desktop\repo\2fa-app' --output-format stream-json 'Execute docs/cursor-closeout-task.md. Only perform the bounded local tests and evidence checks specified there.'
```

`--force` 用于此次已授权的测试执行和结果写入，任务书限制写入范围；不改变永久权限设置。使用现有 CLI 默认模型，没有自动批准外部 MCP。开始已有任务前先查看启动记录与终态，避免重复执行。

本轮实际后台启动由 `work/cursor-cli-setup/run-closeout.ps1` 调用同版官方包的 Node 入口；隐藏窗口，分别保存输出和退出码。`work/` 不纳入源码交付包；上方标准命令可用于后续手工复现。

## 状态与结果

目录：`evidence/closeout-cursor-2026-11-03/`。

- `dispatch.json`：启动时间、PID、版本、任务书。
- `cli-events.jsonl`：CLI 流式事件和会话标识。
- `cli-stderr.log`：错误输出。
- `runner-status.json`：终态退出码；缺失时不能视为完成。
- `REPORT.md` / `results.json`：Cursor 的实际测试及证据核对结果，需与日志一起核对。

## 官方依据

- [安装](https://cursor.com/docs/cli/installation)
- [无界面执行](https://cursor.com/docs/cli/headless)
- [参数](https://cursor.com/docs/cli/reference/parameters)
- [认证与状态检查](https://cursor.com/docs/cli/reference/authentication)
