# ChargeOps · 新能源充电桩运营平台

[![CI](https://github.com/JYKM-silence/ChargeOps/actions/workflows/ci.yml/badge.svg?branch=main)](https://github.com/JYKM-silence/ChargeOps/actions/workflows/ci.yml) [![Java 21](https://img.shields.io/badge/Java-21-007396?logo=openjdk&logoColor=white)](https://openjdk.org/projects/jdk/21/) [![MIT License](https://img.shields.io/badge/License-MIT-blue)](LICENSE)

ChargeOps 是一个 Java 后端实践项目，提供充电站管理后台和车主端 H5，覆盖下单、分时计费与钱包结算。运营人员通过 **Spring AI + DeepSeek 管理助手** 查询经营数据、查看设备告警，并在同一段对话里起草巡检工单。

[AI 管理助手](#ai-管理助手) · [后端设计](#后端设计) · [快速启动](#快速启动) · [界面速览](#界面速览) · [订单 API 演示](docs/投递验收.md#订单演示)

## AI 管理助手

交接班时，运营人员可以在 **AI 管理助手** 里核对经营报表、查看设备告警，并为待处理的告警起草巡检工单。

![DeepSeek 回复同时展示站点订单量、充电量与 1 号桩的设备告警](docs/images/admin-ai-assistant.png)

*截图来自本地 ChargeOps 服务。DeepSeek 实际调用业务工具，报表和告警取自 MySQL 开发库。*

1. 问「按站点查 2026-11-24 的订单量和充电量，再看 1 号桩最近的告警」。报表显示科技园充电站有 1 笔订单，点击数字可核对订单明细。
2. 设备卡片显示 1 号桩的 E-021 告警仍未恢复。接着问「给这台桩起草一份巡检工单，关联未恢复的 E-021 告警」。
3. 核对草稿并点击 **确认创建工单**，正式工单随即进入台账。

<details>
<summary>查看关联 E-021 告警的巡检工单草稿</summary>

![关联 E-021 告警的待确认巡检工单与确认创建按钮](docs/images/admin-ai-ticket-draft.png)

</details>

DeepSeek 通过 Spring AI 选择已注册的业务工具。Java 校验参数，MyBatis 按支付口径汇总订单。员工确认后，后端在同一个事务中创建工单并把工单号写回草稿。重复确认会返回已有单号。 [实现说明](docs/AI运维助手.md) · [启动真实业务后端](#启动真实业务后端)

<details>
<summary>配置 DeepSeek 并运行标注评估</summary>

在启动后端的 PowerShell 中设置 `DEEPSEEK_API_KEY`，默认调用 `deepseek-flash`。 [DeepSeek API 控制台](https://platform.deepseek.com/api_keys) · [后端启动步骤](#启动真实业务后端)

```powershell
$env:DEEPSEEK_API_KEY = [System.Net.NetworkCredential]::new('', (Read-Host 'DeepSeek API Key' -AsSecureString)).Password
```

模型问句解析可用虚构站点运行标注评估。MySQL 集成测试独立核对统计值和订单明细。

```bash
mvn test "-Dtest=AnalyticsQuestionLiveEvalTest" "-Danalytics.eval=true"
```

</details>

## 界面速览

| 管理端 · 充电订单 | 车主端 H5 首页 |
| --- | --- |
| ![充电订单管理列表](docs/images/admin-orders.png) | ![车主端 H5 首页](docs/images/h5-home.png) |

截图来自前端 Mock 模式。可以按下面的命令单独预览界面，也可以连接后端演示真实的业务接口。

## 后端设计

| 场景 | 实现 |
| --- | --- |
| 跨时段、跨日计费 | 按电价切点拆分时间区间，以累计量舍入差分分摊电量，保证分段电量之和等于总电量。建单保存计费模板 ID，账单保留分段电量、电费和服务费。[计费内核](src/main/java/com/chargeops/billing/BillingEngine.java) |
| 两人同时抢一把枪 | 用 MySQL 条件更新抢占枪口并推进订单状态，抢占失败回滚建单。支付先校验车主对订单的归属，再从待支付或支付失败状态进入已支付，重复请求无法再次扣款。[订单服务](src/main/java/com/chargeops/service/impl/ChargingOrderServiceImpl.java) |
| 钱包冻结与结算 | 建单冻结预估金额，结算生成分段账单，支付在同一事务内解冻、扣款并写流水。退款金额以实付为上限。[代码导读](docs/核心代码导读.md) |
| 电表异常挂账 | 保留原始读数和异常原因。运营人员核对后可免收费关单，状态变更、资金解冻和操作记录在同一事务提交。[订单 API 演示](docs/投递验收.md#订单演示) |
| 站点详情缓存 | 逻辑过期后先返回旧快照，由持锁线程异步刷新。站点变更提交后撤销快照和重建锁。[缓存设计](docs/设计决策.md#30-站点详情用-cache-aside写路径只在数据库提交后删缓存) |

## 快速启动

### 只预览界面

准备 Node.js 22 和 pnpm 11，在项目根目录运行：

```bash
cd web
pnpm install --frozen-lockfile
pnpm dev:mock
```

[管理端 5173](http://127.0.0.1:5173/) 和 [车主端 5174](http://127.0.0.1:5174/) 会同时启动。Mock 演示账号为管理端 `admin`、车主端 `13800138000`，密码均为 `123456`。

### 启动真实业务后端

准备 Java 21、Maven 和 Docker Compose。以下命令从项目根目录执行，Compose 自带的 Redis 使用无密码本地配置。

```powershell
docker compose up -d --wait mysql redis
$env:CHARGE_OPS_DB_PORT = '13306'
$env:CHARGE_OPS_REDIS_PORT = '16379'
$env:CHARGE_OPS_REDIS_DB = '0'
$env:SPRING_APPLICATION_JSON = '{"spring":{"data":{"redis":{"password":""}}}}'
mvn spring-boot:run
```

<details>
<summary>Bash 版本</summary>

```bash
docker compose up -d --wait mysql redis
export CHARGE_OPS_DB_PORT=13306 CHARGE_OPS_REDIS_PORT=16379 CHARGE_OPS_REDIS_DB=0
export SPRING_APPLICATION_JSON='{"spring":{"data":{"redis":{"password":""}}}}'
mvn spring-boot:run
```

</details>

Flyway 初始化开发库后，可打开 [Swagger UI](http://localhost:8081/swagger-ui.html) 查看接口。另开一个终端，在 `web` 目录运行 `pnpm dev`，同时启动连接真实后端的管理端和车主端。开发库的车主演示账号为 `13900000001`，管理端仍为 `admin`，密码均为 `123456`。

## 测试与项目边界

- GitHub Actions 在 MySQL 8.4 和 Redis 7.4 上运行 Maven 测试，并检查前端类型和生产构建。[CI 结果](https://github.com/JYKM-silence/ChargeOps/actions/workflows/ci.yml)
- 本地集成测试默认使用专用 MySQL 库 chargeops_test 和 Redis 15 号库，由 Flyway 初始化表结构。[测试与演示](docs/投递验收.md)
- 开发环境下车主可自行启停模拟充电，并选择钱包、微信模拟支付或支付宝模拟支付。商户模式使用第三方收银台和签名通知。[车主操作与商户接入](docs/车主充电与支付.md)

[工程结构](docs/工程结构.md) · [设计决策](docs/设计决策.md) · [变更记录](docs/变更记录.md) · [前端开发](web/README.md) · [MIT License](LICENSE)
