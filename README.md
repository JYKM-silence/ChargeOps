# ChargeOps · 新能源充电桩运营平台

[![CI](https://github.com/JYKM-silence/ChargeOps/actions/workflows/ci.yml/badge.svg?branch=main)](https://github.com/JYKM-silence/ChargeOps/actions/workflows/ci.yml) [![Java 21](https://img.shields.io/badge/Java-21-007396?logo=openjdk&logoColor=white)](https://openjdk.org/projects/jdk/21/) [![MIT License](https://img.shields.io/badge/License-MIT-blue)](LICENSE)

ChargeOps 是一个 Java 后端实践项目，提供充电站管理后台和车主端 H5，覆盖下单、分时计费与钱包结算。运营人员通过 **Spring AI + DeepSeek 管理助手** 查询经营数据、查看设备告警，并在同一段对话里起草巡检工单。

[AI 管理助手](#ai-管理助手) · [RAG 离线评测（44 题）](rag-eval/README.md) · [界面速览](#界面速览) · [后端设计](#后端设计) · [快速启动](#快速启动) · [订单 API 演示](docs/投递验收.md#订单演示)

## AI 管理助手

交接班时，运营人员可以在 **AI 管理助手** 里按站点核对经营数据，同时查看设备告警并起草巡检工单。

![DeepSeek 按实收降序汇总三个站点的订单量、充电量、实收和退款，并核对 1 号桩的告警](docs/images/admin-ai-station-report.png)

*DeepSeek 实际调用 ChargeOps 的业务工具，报表和告警取自 MySQL 开发库。金额来自开发环境的测试钱包。*

1. 问「按站点汇总近 7 天的订单量、充电量、实收和退款，按实收从高到低，再查 1 号桩的告警」。这次查询汇总了 12 笔订单、20.3333 kWh、25.00 元实收和 2.31 元退款。
2. 点击软件园快充站的订单量，可查看参与统计的 5 笔订单。同一条回复还列出了 1 号桩未恢复的 E-021 告警。
3. 为该告警起草巡检工单。员工核对草稿后点击 **确认创建工单**，对话会显示正式工单号。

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

两端均连接本地 ChargeOps 后端。开发库的 3 个站点、5 台充电桩和 10 把枪用于业务演示。样例订单使用项目自带的模拟设备和测试钱包，系统实际执行计量、结算、余额支付与退款。截图中的手机号已遮挡。

### 管理端订单

12 笔样例覆盖已支付、待支付、充电中、待启动、已退款和已取消。列表可按站点、状态和日期筛选。

![订单管理列表展示三个站点的 12 笔样例订单和六种状态](docs/images/admin-orders-showcase.png)

### 经营工作台和车主端

工作台展示近 7 天指标与订单状态分布。车主在 H5 首页可查看钱包、继续处理待支付订单，并找有空闲枪的站点。

| 经营工作台 | 车主端 H5 首页 |
| --- | --- |
| ![近 7 天的经营指标、资源总数、最近订单与订单状态分布](docs/images/admin-dashboard-live.png) | ![车主端展示测试钱包、充电中与待支付订单，以及三个站点的可用充电枪](docs/images/h5-home-showcase.png) |

<details>
<summary>查看跨时段计费账单和订单事件</summary>

科技园充电站的一笔订单跨过 23:00 的电价切点。服务端将 2.5667 kWh 分到高峰和平段，计费分别为 2.92 元和 0.44 元，测试钱包实付 3.36 元。时间轴记录了建单、开充、停充、结算和支付。

![已支付订单的交易概览、高峰和平段账单，以及订单事件时间轴](docs/images/admin-order-billing-live.png)

</details>

## 后端设计

| 场景 | 实现 |
| --- | --- |
| 跨时段、跨日计费 | 按电价切点拆分时间区间，以累计量舍入差分分摊电量，保证分段电量之和等于总电量。建单保存计费模板 ID，账单保留分段电量、电费和服务费。[计费内核](src/main/java/com/chargeops/billing/BillingEngine.java) |
| 两人同时抢一把枪 | 用 MySQL 条件更新抢占枪口并推进订单状态，抢占失败回滚建单。支付先校验车主对订单的归属，再从待支付或支付失败状态进入已支付，重复请求无法再次扣款。[订单服务](src/main/java/com/chargeops/service/impl/ChargingOrderServiceImpl.java) |
| 钱包冻结与结算 | 建单冻结预估金额，结算生成分段账单，支付在同一事务内解冻、扣款并写流水。退款金额以实付为上限。[代码导读](docs/核心代码导读.md) |
| 电表异常挂账 | 保留原始读数和异常原因。运营人员核对后可免收费关单，状态变更、资金解冻和操作记录在同一事务提交。[订单 API 演示](docs/投递验收.md#订单演示) |
| 站点详情缓存 | 逻辑过期后先返回旧快照，由持锁线程异步刷新。站点变更提交后撤销快照和重建锁。[缓存设计](docs/设计决策.md#30-站点详情用-cache-aside写路径只在数据库提交后删缓存) |

## 快速启动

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

Flyway 初始化开发库后，可以查看和调试接口。 [Swagger UI](http://localhost:8081/swagger-ui.html)

### 启动管理端和车主端

准备 Node.js 22 和 pnpm 11，在另一个终端从项目根目录启动前端。

```bash
cd web
pnpm install --frozen-lockfile
pnpm dev
```

两端会连接到本地后端的 8081 端口。开发库预置账号为管理端 `admin`、车主端 `13900000001`，密码均为 `123456`。 [管理端 5173](http://127.0.0.1:5173/) · [车主端 5174](http://127.0.0.1:5174/)

## 测试与项目边界

- GitHub Actions 在 MySQL 8.4 和 Redis 7.4 上运行 Maven 测试，并检查前端类型和生产构建。[CI 结果](https://github.com/JYKM-silence/ChargeOps/actions/workflows/ci.yml)
- 本地集成测试默认使用专用 MySQL 库 chargeops_test 和 Redis 15 号库，由 Flyway 初始化表结构。[测试与演示](docs/投递验收.md)
- 开发环境下车主可自行启停模拟充电，并选择钱包、微信模拟支付或支付宝模拟支付。商户模式使用第三方收银台和签名通知。[车主操作与商户接入](docs/车主充电与支付.md)

[工程结构](docs/工程结构.md) · [设计决策](docs/设计决策.md) · [变更记录](docs/变更记录.md) · [前端开发](web/README.md) · [MIT License](LICENSE)
