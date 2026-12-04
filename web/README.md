# ChargeOps 前端

pnpm workspace 包含 `shared` 公共类型和工具、`admin` 管理端、`h5` 车主端。

在此目录执行 `pnpm install --frozen-lockfile`，再运行 `pnpm dev` 同时启动管理端（5173）和车主端（5174）。单独调试可用 `pnpm dev:admin` 或 `pnpm dev:h5`。后端默认端口是 8081，开发代理由各包的 Vite 配置提供。

`pnpm typecheck` 检查全部包，`pnpm build` 生成两个应用的 dist。运行 `pnpm dev:mock` 可同时预览两端的 Mock 界面，单端预览使用 `pnpm dev:admin:mock` 或 `pnpm dev:h5:mock`。业务验收使用真实后端。

开始和结束充电均可填写设备时间，使用北京时间。待支付倒计时从结算时间计算。管理端异常订单详情支持人工核对后免收费用关单，必须填写原因，后端事务控制状态和解冻资金。

管理端 Mock 提供工作台经营概览。打开侧栏的「AI 管理助手」可以体验经营问数、设备查询、查询工单和确认草稿。连接真实模型时，在后端配置 DeepSeek。 [接入说明](../README.md#ai-管理助手)
