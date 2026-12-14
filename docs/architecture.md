# 系统架构

Stepwise 采用模块化单体：保持毕业项目可读性，同时用端口与适配器隔离文件、状态、缓存和模型，便于后续拆分。

```mermaid
flowchart LR
  U[Vue 3 工作台] -->|REST + SSE| B[Spring Boot API]
  B --> A[Stepwise 顾问]
  A --> T[5 个领域工具]
  T --> P[画像 / 简历 / 岗位]
  T --> S[确定性匹配引擎]
  T --> R[知识检索]
  B --> I[模拟面试状态机]
  B --> W[内存工作集]
  W -->|定时或正常停机| D[快照差异比较]
  D -->|按主键增量写入| DB[(H2 / PostgreSQL)]
  B --> FS[(简历文件卷)]
  B --> C[(Redis 限流)]
```

## Agent 请求链路

```mermaid
flowchart TD
  A[意图路由] -->|已绑定岗位且需要分析| B[岗位差距与近期面试记录]
  A -->|通用问题| C[知识检索]
  B --> C
  C -->|未命中且有补充方向| D[补查一次]
  C -->|其他情况| E[生成回答]
  D --> E
  E --> F[检查内容与结构]
  F -->|可修订| G[反馈初稿]
  G -->|最多一次| E
  F -->|不可用| H[规则兜底]
  F -->|通过| I[SSE 返回回答与引用]
  H --> I
```

## 按主键增量写回

应用启动时从关系表恢复工作集。默认每次写回结束后等待 1.5 秒，正常停机也会触发写回。两个入口共用同步锁。快照相同时跳过数据库事务。

1. 在 [InMemoryStore](../backend/src/main/java/dev/careeragent/infrastructure/InMemoryStore.java) 中先复制子表，再复制父表。已删除岗位对应的会话保留并解除绑定，相关面试和问题从待写快照剔除。
2. [JdbcStatePersistence](../backend/src/main/java/dev/careeragent/infrastructure/JdbcStatePersistence.java) 对比上次提交的快照，先按外键依赖删除子行，再从父表开始插入或更新。业务变更和 ID 水位在同一个事务内提交。
3. 事务成功后才替换比较基准。失败时数据库回滚，下一次从原基准重新比较。旧版单行快照首次迁移仍会完整插入。

该设计面向单个写入实例。每次仍需复制和比较内存数据，开销随总数据量增长。业务请求与快照复制没有全局事务，异常退出可能丢失最近尚未写回的修改。多实例写入需要改为由数据库协调事务和 ID。

## 关键设计决策

1. 模型不直接打分，避免同一输入得到漂移结果；Java 服务是唯一评分源。
2. 外部简历、JD 和知识文档均视为不可信数据；高风险提示注入文本不会进入检索结果。
3. 所有业务资源按 `userId + resourceId` 校验，工具调用通过线程作用域绑定当前用户。
4. H2 与 PostgreSQL 共用同一套关系表和 Flyway 迁移；进程内工作集采用事务性写回，Redis 负责跨实例限流。
5. Spring Security 负责无状态 API 安全上下文，访问令牌支持过期和主动注销，密码使用 BCrypt 保存。
6. 模型未配置或超时时明确降级，不伪造“AI 已分析”；固定评测集与 Micrometer 指标持续验证路由和延迟。

## 检索验证

[对照实验](retrieval-benchmark.md)记录了 BM25、BGE、RRF 和重排的取舍。配置与实际启用条件见[工作流说明](agent-workflow.md)。
