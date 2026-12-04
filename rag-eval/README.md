# ChargeOps RAG 评测工作台

比较 ChargeOps 运维知识库的两轮问答或检索结果，并从退步题找出具体证据。项目提供可离线运行的 Python BM25 检索基线和 Java 问答接口适配器，SQLite 保存运行快照，Streamlit 提供批跑、对比和逐题明细。

## 本机演示

需要 Python 3.11 或更新版本。从仓库根目录执行以下 PowerShell 命令。

```powershell
cd rag-eval
python -m venv .venv
.\.venv\Scripts\python.exe -m pip install -r requirements.txt
.\.venv\Scripts\python.exe -m rag_eval demo
.\.venv\Scripts\python.exe -m streamlit run app.py --server.address 127.0.0.1 --server.port 8502 --browser.gatherUsageStats false
```

打开 [本机工作台](http://127.0.0.1:8502)。首次可在侧栏运行本地检索，也可以载入四题模拟结果。选中「退步」，点开计费题，比较预期章节、实际检索与回答。

## 本地检索实测

Python 按二级标题把 3 份 ChargeOps Markdown 手册切为 31 个章节块，用中文双字与完整故障码建 BM25 倒排索引。运行记录保存题集、语料指纹、策略、分数、检索耗时和命中章节全文。 [BM25 原始综述](https://www.khoury.northeastern.edu/home/vip/teach/IRcourse/IR_surveys/robertson_foundations.pdf)

在侧栏设置检索参数，点击「运行 44 题」。BM25 默认将标题词频按 2 倍计入，建索引时预计算各词对章节的分数贡献。权重 1 可复现原始 BM25，早期运行记录中的标题权重为 1。下面两条命令固定追问上下文和 Top-K，单独比较标题权重。

```powershell
.\.venv\Scripts\python.exe -m rag_eval local --label 'A 原始 BM25' --top-k 4 --context last-user --title-weight 1
.\.venv\Scripts\python.exe -m rag_eval local --label 'B 标题加权' --top-k 4 --context last-user --title-weight 2
```

| 44 题离线评测 | 有答案题命中 @4 | MRR@4 | 无答案题误召回 |
| --- | ---: | ---: | ---: |
| 原始 BM25，最低分 0 | 40/40 | 0.8875 | 4/4 |
| 标题加权，最低分 0 | 40/40 | 0.9229 | 4/4 |
| 标题加权，最低分 5 | 37/40 | 0.8938 | 1/4 |

通信中断告警、该告警的追问和工单闭环追问都从第 2 位升到第 1 位。高温运维追问从第 3 位降到第 4 位。将最低分调到 5 后，少召回了 3 道无答案题，也漏掉了 3 道有答案题。这些结果来自随附的 44 道标注题。

可用 `--min-score` 调整 BM25 最低分，用 `--knowledge-dir` 指定其他 Markdown 语料目录。本地模式评测检索，问答生成走下节 Java 接口。BM25 分数随查询和语料变化，配置与向量相似度阈值分开记录。

## 评测旧版 Java 运维 RAG 接口

在线模式需要部署提供 `/api/admin/ai-ops` 的 Java 版本，例如 [af05238](https://github.com/JYKM-silence/ChargeOps/tree/af05238d879e9da0fe29a32f1076bdb7899b9243)。当前主线使用另一套管理助手接口。离线 BM25 和模拟演示都可以独立运行。

只检索需要 Ollama 嵌入模型、pgvector 和有效知识索引，问答模式另外需要启用运维问答模型。默认服务端口是 8081。使用管理员登录返回的 token，在 PowerShell 当前进程设置 `CHARGEOPS_ADMIN_TOKEN`。下面的命令会隐藏输入，凭证仅用于调用服务。

```powershell
$env:CHARGEOPS_ADMIN_TOKEN = [System.Net.NetworkCredential]::new('', (Read-Host 'ChargeOps 管理员 token' -AsSecureString)).Password
.\.venv\Scripts\python.exe -m rag_eval run --mode retrieval --label 'A'
.\.venv\Scripts\python.exe -m rag_eval run --mode chat --label '问答基线'
```

- 检索调用 `GET /api/admin/ai-ops/knowledge/search`。问答调用 `POST /api/admin/ai-ops/chat`，保存返回的检索词、片段摘要和回答。对应 ChargeOps 的运维 RAG 链路。
- 用 `--url` 指定另一套测试实例。要比较 Top-K 或阈值，调整服务端配置后重跑同一模式。CLI 的 `--top-k`、`--threshold` 只记录实际服务配置。
- 每轮保存题集摘要、配置及明细。可比较同一题集、模式和来源的运行。数据默认写入 `runs.sqlite3`，可用 `--db` 改 CLI 位置，并通过 `RAG_EVAL_DB` 指定界面读取的同一文件。
- 只检索模式标记 5 道追问题为跳过。问答模式为每道题生成独立会话，按序重放前序用户问题并保留实时答复。实时答复可能改变「第二点」之类指代的含义，可在明细中核对。

## 评分口径

- **Hit@K** 按有答案题计算，前 K 条命中任一标注章节即记一命中。**MRR@K** 对同一批题取首次命中排名倒数的平均，漏检记零。K 由本地配置或 Java 服务端的返回上限决定。
- **无答案题误召回率** 统计无答案题中返回了检索片段的比例，与模型是否明确说明资料不足分别判断。
- **回答规则通过率** 对配置了规则的回答检查关键短语组或拒答措辞。当前 44 道题中 20 道有规则，规则覆盖和原始回答在界面可见。短语通过率衡量规则覆盖，完整语义正确性与摘要中的事实支持仍需人工判断。
- **运行状态** 分开记录成功、失败、跳过，A/B 指标只比较两轮都成功的样例。接口提供的相似度和摘录用于定位。若整轮都没有召回片段，先检查 Java 服务的嵌入模型和索引状态。

## 测试

```powershell
.\.venv\Scripts\python.exe -m unittest discover -s tests -v
```

测试覆盖评分分母、章节匹配、SQLite 保存、HTTP 接口契约、追问会话隔离和界面筛选。演示相似度、回答及其统计结果来自固定样例。
