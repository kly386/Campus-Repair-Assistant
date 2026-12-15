# LoadRunner 性能测试资产

本目录存放 Campus Repair Assistant 的 LoadRunner 性能测试可入库资产（脚本/场景/报告）。

## 为什么放在 `docs/`
- 本仓库的交付文档统一放在 `docs/`（SQL、说明文档、测试相关资料也在此目录）。
- 这里放的是**可版本管理的测试资产**：报告、VuGen 脚本源码、Controller 场景 `.lrs`，便于评审和复现。
- **不入库**的内容：原始结果与日志（`.lrr/.lra/.mdb/.eve/.log`、Analysis HTML 导出包）、本地 token/密码/`.env`。这些体积大、含本地绝对路径或敏感信息，应保存在本地结果目录（如 `D:\Campus-Repair-Assistant-LoadRunner`）。

> 如果后续团队约定单独建 `tests/performance/`，可整体迁移；当前放 `docs/performance-loadrunner/` 不影响使用。

## 目录
- `LoadRunner性能测试报告.md`：性能测试报告（含测试对象、场景、结果、结论）
- `script/Campus-Repair-Assistant-HTTP/`：VuGen 脚本
- `scenarios/`：Controller 场景（10U/30U/50U）

## 执行前注意
- 将 `script/Campus-Repair-Assistant-HTTP/vuser_init.c` 中的 `<ADMIN_JWT_TOKEN>` 替换为本地有效管理员 JWT（仅本地替换，不提交）。
- 请求需携带固定指纹头 `X-Client-Fingerprint: loadrunner-sync`（脚本已包含）。
