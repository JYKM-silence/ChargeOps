# AI 运维助手

在管理端输入「1 号桩报通信中断，怎么排查？」助手先检索手册，再按需查询设备和告警。演示数据中，1 号桩有一条未恢复的 `E-021` 告警。手册建议先确定是单桩离线还是整站离线，助手可以把这条建议和实际查到的演示记录一起呈现。

[E-021 手册](../src/main/resources/knowledge/故障码说明.md) · [演示数据](../src/main/resources/db/migration/V5__ai_ops_seed.sql)

## 本地演示

先按 [README](../README.md#启动真实业务后端)启动 MySQL 和 Redis。安装 Ollama 后，在另一个终端拉取模型并启动向量库：

```bash
ollama pull qwen3:8b
ollama pull bge-m3
docker compose up -d --wait pgvector
```

保持 Ollama 服务可用。启动或重启后端后，用 `pnpm dev:admin` 启动管理端。用演示账号 `admin` 登录，打开 **AI 运维助手**。首次演示时可用页面中的「重建知识库索引」载入手册。

1. 问「E-021 是什么意思？请列出排查步骤。」查看回答和本轮召回的手册片段。
2. 在同一对话追问「那第二步怎么做？」观察助手是否利用前文补全检索问题。
3. 问「查一下 ID 为 1 的充电桩，最近的通信中断恢复了吗？」查看模型根据告警记录给出的回答。
4. 请助手为这起通信异常准备工单草稿。核对桩号、告警、标题和处理描述后，点击「确认创建工单」，再到工单列表查看单号。

设备状态和告警来自 ChargeOps 数据库，现有演示集包含预置记录。

## 一次问答如何执行

1. **补全追问。** 当前问题带有指代词时，[QueryRewriter](../src/main/java/com/chargeops/ai/QueryRewriter.java) 可根据会话历史补全检索词。改写只用于检索，生成回答时仍传用户原话。
2. **检索资料。** [KnowledgeBaseServiceImpl](../src/main/java/com/chargeops/service/impl/KnowledgeBaseServiceImpl.java) 建索引时按二级标题拆分 Markdown，把标题和正文一起用 `bge-m3` 向量化并存入 pgvector。问答时按检索词取相近的片段，默认最多 4 段。
3. **按需调用业务工具。** [AiOpsServiceImpl](../src/main/java/com/chargeops/service/impl/AiOpsServiceImpl.java) 将问题、检索资料和工具交给本地 Qwen。模型选择工具和参数，Spring AI 调用对应的 Java 方法，再把查询结果交给模型。
4. **返回回答和参考资料。** 回答由模型生成，参考资料列表由后端从本轮召回的片段构建，供人工核对。

## 业务工具

| Java 方法 | 业务行为 |
| --- | --- |
| `getPileStatus(pileId)` | 查询设备状态、充电枪状态和最后一次心跳记录 |
| `getRecentAlarms(pileId)` | 查询近期告警及其恢复状态 |
| `findSimilarResolvedTickets(alarmCode)` | 查询关联同一故障码且已完成的工单，供排查时参考 |
| `draftMaintenanceTicket` | 校验目标桩和关联告警，准备当前问答的工单草稿 |

工具的调用顺序由模型按问题决定。问答成功后，返回可预览的草稿，有效期为 30 分钟。确认接口从员工登录上下文取得身份，在一个 MySQL 事务内锁定本人的草稿、创建工单并保存单号。确认请求超时后可重试，同一草稿返回已创建的单号。

## 接口与评估

| 管理端接口 | 用途 |
| --- | --- |
| `POST /api/admin/ai-ops/chat` | 提问，用上一次响应里的 `sessionId` 继续同一会话，并返回可选的 `ticketDraft` |
| `POST /api/admin/ai-ops/ticket-drafts/{draftId}/confirm` | 确认本人草稿，返回正式工单单号 |
| `GET /api/admin/ai-ops/knowledge/search?query=E-021` | 查看向量检索命中的片段 |
| `POST /api/admin/ai-ops/knowledge/reload` | 用随应用提供的 Markdown 重建索引 |

AI 检索评估需要本地 MySQL、Redis、pgvector 和 Ollama 向量模型。使用演示向量库运行，评估会重新加载知识文档。

```bash
mvn test -Dtest=RagRetrievalEvalTest -Drag.eval=true
```

该评估输出 Recall@K、MRR 和无答案样本的误召回情况，衡量的是文档检索质量。模型对最终建议的准确性仍需逐条核对。[评估代码](../src/test/java/com/chargeops/ai/RagRetrievalEvalTest.java) · [标注样本](../src/test/resources/rag/eval-set.json)
