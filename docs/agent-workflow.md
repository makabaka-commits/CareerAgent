# Stepwise 的顾问对话

聊天入口保持不变。AgentChatService 为每次请求创建独立的 CareerWorkflow，使用 LangGraph4j 的 StateGraph 运行。图状态记录意图、复习方向、命中数、回答和降级原因。工具、调用者和事件回调仅在当前请求内使用。历史对话仍由原消息存储提供，没有图断点恢复。

```mermaid
flowchart LR
  A[识别意图] -->|已绑定岗位且非通用问题| B[读取面试记忆与岗位差距]
  A -->|其他| C[检索原问题]
  B --> C
  C -->|零命中且有岗位方向| D[最多用三个技能补查一次]
  C -->|其他| E[Spring AI 生成与工具调用]
  D --> E
  E --> F[检查回答]
  F -->|通过| G[保存并返回]
  F -->|首次不完整| R[携带初稿复核一次]
  R --> E
  F -->|模型不可用或修订后仍不完整| H[规则回答]
  H --> G
```

非通用问题按当前用户和岗位读取最近三次已完成的面试报告。每项技能只取最近一次评分，低于 60 分的最多选三项，作为复习和补查方向。记录随原有 JDBC 数据保存，不额外存储原始回答副本。

意图判断使用关键词规则。三天计划的校验检查长度和三天标记，不检测事实正确性。页面的“检索参考”展示提供给生成环节的候选材料，不保证模型逐条引用。消息 metadata 包含 intent、steps、retrievedIds、fallbackReason。原因包括 model_disabled、timeout、model_error、incomplete。

## 检索方式

共享文档写入接口 POST /api/v1/admin/knowledge/documents 默认禁写，配置 RAG_EDITOR_ID 为可信用户的数字 ID 后该用户可写入。请求字段为 title、source、topic、section、content，响应 data 改为片段数组。正文上限 10 万字符，优先在换行或句号处切分，每片最多 480 个 UTF-16 单元，相邻片段重叠约 48 个单元。旧文档不会自动重新分块。

每条知识片段作为一篇短文，中文取相邻双字，英文取词。主题与可疑指令过滤后按 BM25 排序。可选向量检索按余弦相似度筛选（初始阈值 0.45），两路各取前 20，有向量候选时按 BM25 1.25、向量 0.75 的权重累加 权重/(5+排名)，无向量候选时沿用词法通道 1/(60+排名)，再按归一化融合分（65%）、查询词覆盖率（25%）、完整短语匹配（10%）重排，按正文去重。score 是排序分值。向量缓存在进程内，重启后首次查询重新计算。知识库小，当前按请求扫描全部候选，未接入向量数据库。

本地默认使用 LangChain4j 的 BGE Small 中文 v1.5 量化模型，在 JVM 内使用 ONNX 推理。首次使用需加载模型。RAG_LOCAL_BGE=false 可关闭。prod 默认关闭，设置 RAG_LOCAL_BGE=true 可开启。模型依赖随 Maven 下载，打包体积会增加。

远程向量模型优先于本地 BGE。使用兼容 Spring AI OpenAI Embedding 接口的服务时，在 IDEA 的环境变量里分别配置以下参数并重启。

- AI_EMBEDDING_PROVIDER=openai
- SPRING_AI_OPENAI_EMBEDDING_BASE_URL 填向量服务地址
- SPRING_AI_OPENAI_EMBEDDING_API_KEY 填该服务密钥
- SPRING_AI_OPENAI_EMBEDDING_OPTIONS_MODEL 填该服务支持的向量模型名

配置远程服务后，查询文本和知识库片段会发往该服务。不要把密钥放进仓库。向量调用抛出异常时保留 BM25 结果。慢请求仍可能增加延迟，生成和修订共享从请求开始计时的剩余预算，预检索本身没有强制超时。

## 本地验证

沿用 README 启动方式。未配置模型时，提问“Redis TTL”应能看到缓存设计和规则保障模式。绑定岗位后问“给我一份三天准备计划”，展开处理过程，观察原问题无命中时是否补查岗位技能。切换岗位后会开启新会话。

CareerWorkflowTest 检查分支与证据传递，KnowledgeServiceTest 验证六条固定查询的首位结果、无关问题、真实 BGE 零词汇重叠召回、分块及异常回退。AuthIntegrationTest 覆盖登录后的对话接口。固定样例只用于回归，不能作为真实用户准确率。
