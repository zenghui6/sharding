---
id: "004"
title: "路由引擎设计：从 SQL AST 到目标库表"
type: grilling
status: resolved
claimed_by: agent
blocked_by: ["002", "003"]
labels: [wayfinder:grilling]
---

## Question

给定一条 SQL 的 AST 和分片规则，如何计算出目标数据源和物理表？

需要决策的设计问题：

1. **路由输入**：路由引擎的输入是什么？（SQL AST + 分片规则 + 分片键值提取结果）
2. **分片键值提取**：如何从 SQL 的 WHERE 条件中提取分片键的值？= / IN / BETWEEN 各自如何处理？
3. **路由结果模型**：路由结果如何表达？参考 ShardingSphere 的 `RouteUnit`（数据源 + 物理表列表）和 `SQLRouteResult`
4. **精确路由 vs 广播路由**：当 SQL 不包含分片键时，如何决定是全库广播还是单库执行？
5. **INSERT 路由**：INSERT 语句的分片键在 VALUES 中，如何提取并路由？

### 上下文

- 依赖 SQL 解析方案（#002）确定 AST 结构
- 依赖分片策略模型（#003）确定算法接口

---

## Resolution

### 1. 路由结果模型：RouteUnit 分组 + 显式路由类型标志

```java
class RouteUnit {
    String dataSourceName;       // 物理数据源名，如 "ds_0"
    List<String> tableNames;      // 该数据源上的物理表名列表，如 ["t_order_0", "t_order_1"]
}

enum RouteType {
    PRECISE,    // 精确路由：SQL 包含分片键条件，路由到部分分片
    BROADCAST   // 广播路由：SQL 不含分片键条件，路由到所有分片
}

class SQLRouteResult {
    RouteType routeType;          // 显式标志，下游据此优化
    List<RouteUnit> routeUnits;   // 按数据源分组的目标
}
```

**显式标志的价值**：下游引擎直接读取 RouteType 决定优化策略——广播时不需要归并排序（结果无序拼接即可），精确路由时才需要流式归并。避免下游靠 RouteUnit 数量推断。

### 2. 路由输入

```java
class RouteInput {
    SQLStatement ast;             // Druid 解析的 AST（见 #002）
    ShardingRule shardingRule;    // 分片规则（含 TableRule + ShardingStrategy，见 #003）
    List<Object> parameters;      // PreparedStatement 参数（用于 WHERE 中 ? 占位符的值）
    HintManager hintManager;      // Hint 上下文（ThreadLocal，见 #003 Hint 策略）
}
```

### 3. 分片键值提取：WHERE 树遍历 + 条件类型映射

路由引擎遍历 Druid 的 WHERE 表达式树，针对不同节点类型提取分片键值：

```
WHERE user_id = 123
  → SQLBinaryOpExpr(user_id, =, 123)
  → 列名匹配分片键 → PreciseShardingValue(column="user_id", value=123)
  → 调用 PreciseShardingAlgorithm.doSharding()

WHERE user_id IN (1, 2, 3)
  → SQLInListExpr(user_id, [1,2,3])
  → 列名匹配 → PreciseShardingValue(column="user_id", values=[1,2,3])
  → 对每个值分别调用 PreciseShardingAlgorithm.doSharding()，合并结果

WHERE user_id BETWEEN 1 AND 10
  → SQLBetweenExpr(user_id, 1, 10)
  → 列名匹配 → RangeShardingValue(column="user_id", lower=1, upper=10)
  → 调用 RangeShardingAlgorithm.doSharding()

WHERE user_id > 5
  → SQLBinaryOpExpr(user_id, >, 5)
  → 列名匹配 → RangeShardingValue(column="user_id", lower=5, upper=∞)
  → 调用 RangeShardingAlgorithm.doSharding()
```

**AND / OR 处理**：
- **AND 条件**：所有子条件都提取，取交集
- **OR 条件**：含分片键的 OR 分支无法精确路由（OR 意味着两个条件满足其一即可），退化为 BROADCAST

**未匹配分片键**：WHERE 中没有分片键条件 → BROADCAST 到所有 DataNode

### 4. 精确路由 vs 广播路由

| SQL 包含分片键 | 路由类型 | 行为 |
|:-:|:-:|:--|
| 是（= / IN / BETWEEN / > / <） | PRECISE | 算法计算目标 DataNode |
| 否 | BROADCAST | 所有 DataNode 全部执行 |
| OR 含分片键 | BROADCAST | 无法精确，退化广播 |
| Hint 策略 | PRECISE | 值来自 HintManager，不从 SQL 提取 |
| None 策略 | BROADCAST | 该表不分片，全部执行 |

### 5. INSERT 路由

INSERT 语句的分片键在 VALUES 中，不在 WHERE 里。

**单行 INSERT**：
```sql
INSERT INTO t_order (user_id, order_id, status) VALUES (123, 456, 'PAID')
```
1. 从 INSERT 的列列表中找到分片键列的位置（user_id 在第 0 位）
2. 从 VALUES 中取对应位置的值（123）
3. 构造 PreciseShardingValue(column="user_id", value=123)
4. 调用 PreciseShardingAlgorithm.doSharding() → 唯一目标 DataNode

INSERT 总是 PRECISE 路由（一条记录只能插到一个分片）。

**批量 INSERT**：
```sql
INSERT INTO t_order (user_id, order_id, status) VALUES (123, 456, 'PAID'), (456, 789, 'PAID')
```
多行 VALUES 可能路由到不同分片。路由引擎按行分别计算目标 DataNode，然后按数据源分组。

**拆分职责**：路由结果只标记目标数据源（RouteUnit 列表），**改写引擎（#007）自己拆 VALUES**。路由引擎职责单一——只管"算出目标库表"，不管"怎么拆 SQL"。改写引擎根据路由结果中的目标数据源，重新解析 VALUES 并按数据源拆分成多条物理 INSERT。

### 对后续 ticket 的影响

- **#007 SQL 改写引擎** → 已解除阻塞。改写引擎接收 SQLRouteResult，对每个 RouteUnit 生成物理 SQL：表名替换 + 分页改写 + 批量 INSERT 拆分。
- **#008 归并算法** → 仍被 #007 阻塞。但可以预知：BROADCAST 路由的归并用迭代归并（顺序拼接），PRECISE 路由 + ORDER BY 用流式归并。
- **#009 执行引擎** → 仍被 #001 阻塞（#001 已 resolved）。但 #009 也依赖 #004，现已解除。
- **元数据管理（fog）** → 路由引擎的 INSERT 列位置查找依赖表元数据（列名 → 列序），此 fog 部分锐化，但仍需整体设计才能 ticket。
