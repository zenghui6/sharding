# Wayfinder Map: 从零设计一个 MySQL 数据分片中间件

> Label: `wayfinder:map` · 本文件是索引，不是详情库。每个决策的详情只存在于它的 ticket 中。

## Destination

一份完整的设计文档/技术方案（spec），描述如何从零构建一个类似 ShardingSphere-JDBC 的 **MySQL 数据分片中间件**。聚焦单表 DML/DQL + 分页的 SQL 路由与改写，以理解核心设计原理为目的。技术栈为 Java 8+ / Maven / JDBC 4.0+ 包装。

## Notes

- **领域**: 分布式数据库中间件、JDBC 增强、数据分片（sharding）
- **技能**: 每个 session 工作于某个 ticket 时，应参考 `/grilling` 和 `/domain-modeling` 技能
- **技术约束**: Java 8+、Maven、JDBC 4.0+、仅 MySQL、基础 DML/DQL（单表 + 分页，无跨库 JOIN）
- **受众**: 以理解原理为主，不一定要实现
- **参考实现**: Apache ShardingSphere（了解其架构，但 spec 应有自己的设计论证）
- **Tracker**: 本地 markdown tracker — ticket 文件位于 `wayfinder/tickets/`，blocking 关系通过各 ticket frontmatter 的 `blocked_by` 字段表达

## Decisions so far

- [MySQL SQL 解析方案选型调研](tickets/002-sql-parsing-approach.md) — 推荐使用 Druid SQL Parser：AST 直接可变、MySQL DML/DQL 支持完整、低门槛，最适合聚焦分片核心原理的目标
- [JDBC 包装架构：如何包装 JDBC 4.0+ 接口](tickets/001-jdbc-wrapping-architecture.md) — 装饰器模式包装 JDBC 接口；ShardingConnection 懒加载 + Map 缓存复用物理连接；ShardingPreparedStatement 分层委托给 ShardingEngine 编排流水线；ShardingResultSet 内联归并逻辑
- [分片策略模型：分片键、算法、策略如何抽象](tickets/003-sharding-strategy-model.md) — DataNode=数据源名+物理表名（行表达式作配置语法糖）；三种独立算法接口（精确/范围/Hint）；三种策略类型（Standard/Hint/None）；不纳入绑定表、广播表、复合分片
- [路由引擎设计：从 SQL AST 到目标库表](tickets/004-routing-engine.md) — RouteUnit 分组输出+PRECISE/BROADCAST 显式标志；WHERE 树遍历按条件类型映射算法（AND 交集/OR 退化广播）；INSERT 从 VALUES 提取分片键、拆分留给改写引擎
- [分布式主键生成方案](tickets/005-distributed-key-generation.md) — Snowflake 算法（64位 long）；时钟回拨报拒继绝；worker ID 配置指定；路由前生成（流水线更新为 parse→generateKey→route→rewrite→execute→merge）；简单接口 KeyGenerator.generateKey()
- [配置模型设计：分片规则如何配置和加载](tickets/006-configuration-model.md) — YAML 为主+Java API 为辅，统一对象模型（ShardingRule/TableRule/DataNode）；Groovy 行表达式 `${0..1}` 作语法糖加载时展开；fail-fast 全量校验+不可变对象
- [SQL 改写引擎设计：逻辑 SQL → 物理 SQL](tickets/007-sql-rewriting-engine.md) — Druid AST 直接操作+SQLUtils 重新生成；表名 setName 替换；分页改写 LIMIT 0,offset+count；ORDER BY 保留不改写；AVG 不纳入；批量 INSERT VALUES 按数据源拆分
- [归并算法设计：ShardingResultSet 内的多分片结果合并](tickets/008-merge-engine.md) — 有 ORDER BY→PriorityQueue 多路归并排序（流式）；无 ORDER BY→迭代顺序拼接；分页用 skip+take 计数器跳过 offset 取 count；不纳入内存归并
- [执行引擎设计：多数据源并发执行模型](tickets/009-execution-engine.md) — 同步串行执行（for 循环逐个）；连接保持打开支持流式归并；串行收集 ResultSet 列表传给归并层；快速失败+清理已打开资源
- [ShardingAlgorithm 与 KeyGenerator 可插拔扩展机制](tickets/010-algorithm-extensibility.md) — 混合加载（YAML 类名/类型名+反射，Java API 直接传实例）；init(Properties) 注入属性；TypedSPI 统一接口+类型注册表；内置 MOD/HASH_MOD/INLINE/SNOWFLAKE
- [事务模型：ShardingConnection 的事务语义](tickets/011-transaction-model.md) — autoCommit/隔离级别懒设置+状态记录；commit/rollback 尽力执行+聚合异常报告失败列表；明确声明跨库非原子性限制；SavePoint 不支持抛 SQLFeatureNotSupportedException
- [连接池与资源管理策略](tickets/012-connection-pool-resource-management.md) — 委托底层连接池（HikariCP 等）会话级复用，不自建池；分层跟踪 Statement/ResultSet + close 级联清理防泄漏；不自建连接池/不用 PhantomReference

## Not yet specified

- **元数据管理** — 表元数据、列元数据如何加载和缓存。#004 确认 INSERT 路由需要列名→列序查找。此项作为实现细节在 spec 文档中简要描述即可，不足以构成独立设计决策——所有核心引擎设计已完成。

> **路线已走完。** 所有核心设计决策（#001-#012）已走完，最终 spec 文档已生成：[docs/sharding-middleware-spec.md](../docs/sharding-middleware-spec.md)（10 章 / 1697 行 / 13 张 Mermaid 图表），覆盖完整流水线 `parse → generateKey → route → rewrite → execute → merge` 及运行时资源管理。

## Out of scope

- 读写分离（read-write splitting）
- 分布式事务（XA / BASE / Saga）
- 数据加密
- 影子库（shadow database）
- 数据库发现 / 高可用
- 跨库 JOIN 及其归并
- DDL 路由
- 多数据库方言抽象（仅支持 MySQL）
