# ChargeOps · 新能源充电桩运营平台

[![CI](https://github.com/JYKM-silence/ChargeOps/actions/workflows/ci.yml/badge.svg?branch=main)](https://github.com/JYKM-silence/ChargeOps/actions/workflows/ci.yml) [![Java 21](https://img.shields.io/badge/Java-21-007396?logo=openjdk&logoColor=white)](https://openjdk.org/projects/jdk/21/) [![MIT License](https://img.shields.io/badge/License-MIT-blue)](LICENSE)

ChargeOps 是一个 Java 后端实践项目，提供充电站管理后台和车主端 H5。车主可以下单、查看分时账单并支付，运营人员可以管理站点、设备与电价，并在 AI 管理助手里查询经营数据、诊断设备和跟进工单。

[界面速览](#界面速览) · [快速启动](#快速启动) · [订单 API 演示](docs/投递验收.md#订单演示) · [AI 管理助手](#ai-管理助手)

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

## AI 管理助手

在管理端侧栏打开 **AI 管理助手**，可以在同一段对话中提问和追问。

- **经营问数**　问「本月每天充电量和订单量」。报表展示北京时间、支付口径和分组，点击数值核对订单。
- **设备运维**　问「现在有哪些离线充电桩，1 号桩最近有哪些告警」。回复可附心跳、枪状态和故障码说明。
- **运维工单**　问「有哪些待处理工单」，再追问「给 1 号桩起草一份巡检工单」。核对草稿并点击确认后，工单进入台账。

Spring AI 将可用的业务工具交给 DeepSeek。Java 校验模型给出的参数，MyBatis 计算统计值并查询相应设备和工单。订单量、充电量、实收和退款分别按下单、结束、支付和退款日期统计。模型接收问题、近期对话及工具返回的汇总或运维摘要。

在启动后端的终端设置 `DEEPSEEK_API_KEY`，默认调用 `deepseek-flash`。PowerShell 中可隐藏输入内容。

```powershell
$env:DEEPSEEK_API_KEY = [System.Net.NetworkCredential]::new('', (Read-Host 'DeepSeek API Key' -AsSecureString)).Password
mvn spring-boot:run
```

没有配置密钥时，助手显示待配置状态。工作台统计、设备和工单页面仍可打开。管理端 Mock 可用演示数据体验完整交互。 [DeepSeek API 控制台](https://platform.deepseek.com/api_keys) · [接入与工单流程](docs/AI运维助手.md)

配置密钥后，可以运行问题标注评估。评估只使用虚构站点。MySQL 集成测试独立核对统计值和订单明细。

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
