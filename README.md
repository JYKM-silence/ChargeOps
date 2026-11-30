# ChargeOps · 新能源充电桩运营平台

[![CI](https://github.com/JYKM-silence/ChargeOps/actions/workflows/ci.yml/badge.svg?branch=main)](https://github.com/JYKM-silence/ChargeOps/actions/workflows/ci.yml) [![Java 21](https://img.shields.io/badge/Java-21-007396?logo=openjdk&logoColor=white)](https://openjdk.org/projects/jdk/21/) [![MIT License](https://img.shields.io/badge/License-MIT-blue)](LICENSE)

ChargeOps 是一个 Java 后端实践项目，提供充电站管理后台和车主端 H5。车主可以下单、查看分时账单并用钱包余额支付，运营人员可以管理站点、设备、电价和工单，并在工作台查询充电经营数据。

[界面速览](#界面速览) · [快速启动](#快速启动) · [订单 API 演示](docs/投递验收.md#订单演示) · [充电经营问数](#充电经营问数)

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

## 充电经营问数

在管理端打开 **工作台 → 充电经营问数**，例如输入「近 7 天各站实收金额，从高到低」或「本月每天充电量和订单量」。可以按站点、日期分组，筛选支付方式和口径，点击指标查看对应的订单明细。

Spring AI 调用 Ollama 将问题解析为结构化查询。后端校验指标、日期、站点及支付条件后，用预定义的 MyBatis SQL 对符合条件的 MySQL 订单做全量聚合。可查询订单量、充电量、实收金额和退款金额，分别按建单、充电结束、收款和退款的日期统计。日期采用中国标准时间。旧订单按数据库已记录的业务时间归属。

工作台概览和运维工单可随业务后端运行。使用自然语言查询时，安装 Ollama 并准备配置的聊天模型。

```bash
ollama pull qwen3:8b
```

模型地址和名称可通过 `CHARGE_OPS_OLLAMA_URL` 和 `CHARGE_OPS_OLLAMA_CHAT_MODEL` 指定。未部署 Ollama 的环境可用 `CHARGE_OPS_AI_CHAT_PROVIDER=none` 关闭模型调用。管理端 Mock 提供演示数据，可直接体验问数和指标明细。

用本地模型运行标注评估，查看问题解析和澄清的准确率。MySQL 集成测试单独验证聚合金额与订单明细。

```bash
mvn test "-Dtest=AnalyticsQuestionLiveEvalTest" "-Danalytics.eval=true"
```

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
