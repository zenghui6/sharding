---
id: "005"
title: "分布式主键生成方案"
type: grilling
status: resolved
claimed_by: agent
blocked_by: ["003"]
labels: [wayfinder:grilling]
---

## Question

分片场景下插入数据时，如何生成全局唯一主键？

需要决策的设计问题：

1. **是否需要**：如果分片键不是自增主键，是否仍需要分布式 ID 生成？（分片键可能是业务字段如 user_id）
2. **方案选型**：
   - 雪花算法（Snowflake）：时钟回拨如何处理？机器位如何分配？
   - 号段模式（Leaf-Segment）：需要依赖数据库表，是否引入额外依赖？
   - UUID：简单但无序，影响 B+ 树插入性能
   - 数据库自增 + 步长：每个库不同起始值和步长
3. **生成时机**：在 SQL 改写阶段生成并替换，还是在 JDBC 层拦截？
4. **接口设计**：KeyGenerator 接口如何抽象，使其可插拔？

### 上下文

- 依赖分片策略模型（#003）确定分片键语义
- 以理解原理为主

---

## Resolution

### 1. 是否需要：纳入

分片场景下每个物理库的 auto-increment 从 1 开始，不同库会产生重复主键。即使分片键是业务字段（如 `user_id`），主键（如 `order_id`）仍需要全局唯一。中间件提供分布式主键生成能力。

### 2. 方案选型：雪花算法（Snowflake）

64 位 long 型 ID：
```
| 1 bit 符号位 | 41 bit 时间戳(ms) | 10 bit worker ID | 12 bit 序列号 |
```

- 纯内存计算，无外部依赖，性能极高
- 趋势递增（时间戳在高位），对 B+ 树插入友好
- 单机每毫秒可生成 4096 个 ID

**不纳入** UUID（无序，影响插入性能）、号段模式（需额外数据库表）、数据库自增+步长（扩容困难）。

### 3. 时钟回拨处理：报拒继绝

检测到当前时间 < 上次生成时间戳时：
- 回拨幅度 ≤ 阈值（如 10ms）：自旋等待追上
- 回拨幅度 > 阈值：直接抛出 `ClockBackwardsException`，拒绝生成

**理由**：保护数据正确性优先于可用性。时钟回拨是异常情况，报错比生成重复 ID 安全。简单且符合"理解原理"的目标。

### 4. 机器位分配：配置指定

Worker ID 在配置文件中手动指定（如 `worker-id: 0`）。10 位最多支持 1024 个节点。

**理由**：最简单、零依赖。容器化动态 IP 场景不是本次重点。配置指定的方式让 worker ID 分配显式可控。

### 5. 生成时机：路由之前

**流水线更新**为：
```
parse → generateKey → route → rewrite → execute → merge
```

比 #001 定义的原始流水线多了一步 `generateKey`。解析 AST 后、路由前生成主键，注入到 INSERT 的 VALUES 中。

**理由**：如果主键同时是分片键（如 `order_id` 既是主键又是分片键），必须在路由前生成，否则路由引擎拿不到分片键值。统一在路由前生成，无论主键是否是分片键都能正确处理，无需特殊 case。

**生成逻辑**：
1. 检测 INSERT 语句的主键列（从 TableRule 配置获取列名）
2. 如果 VALUES 中主键位置为 null 或占位符未设值 → 调用 KeyGenerator 生成
3. 将生成的值注入 AST 的 VALUES 节点
4. 后续路由步骤可正常使用

### 6. 接口设计：简单接口

```java
interface KeyGenerator {
    Comparable<?> generateKey();
}
```

- 返回 `Comparable<?>`：Snowflake 返回 `Long`，未来扩展可返回其他类型
- 列名（主键列）不放在接口里，放在 `TableRule` 配置中：`TableRule { String keyGenerateColumn; KeyGenerator keyGenerator; }`
- 与 #003 的设计风格一致：接口职责单一，配置和接口分离

### 对后续 ticket 的影响

- **流水线更新**：#001 定义的 `ShardingEngine.execute()` 需要更新为 6 步：`parse → generateKey → route → rewrite → execute → merge`。这不改变 #001 的架构决策（分层委托），只是编排方法多一行。
- **#007 SQL 改写引擎** → 生成时机在改写之前，改写引擎不需要再处理主键生成，VALUES 中的主键值已在路由前注入。
- **#010 ShardingAlgorithm 扩展机制** → KeyGenerator 的可插拔扩展与 ShardingAlgorithm 是同一设计模式。KeyGenerator 扩展机制迷雾已可锐化，与 #010 合并处理。
