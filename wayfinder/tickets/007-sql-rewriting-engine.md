---
id: "007"
title: "SQL 改写引擎设计：逻辑 SQL → 物理 SQL"
type: grilling
status: resolved
claimed_by: agent
blocked_by: ["002", "004"]
labels: [wayfinder:grilling]
---

## Question

如何将逻辑 SQL 改写为可在物理库表上执行的物理 SQL？

需要决策的设计问题：

1. **表名改写**：逻辑表名 → 物理表名替换。在 AST 上如何操作？是遍历 AST 替换表名节点，还是字符串级替换？
2. **分页改写**：
   - MySQL `LIMIT offset, count` 的改写：分片场景下，取第 N 页数据时，每个分片需要取 `offset + count` 条，然后归并后取第 N 页。改写规则？
   - `LIMIT` 不存在时的处理
3. **AVG 改写**：`AVG(col)` 需要改写为 `SUM(col), COUNT(col)` 再在归并层计算平均值。本次范围（基础 DML/DQL）是否纳入？
4. **ORDER BY 改写**：分片场景下，如果用户 SQL 有 ORDER BY，每个分片都需要排序才能归并。是否需要改写？
5. **改写引擎的架构**：改写是基于 AST 的 token 级替换（保留原始 SQL 格式），还是重新生成 SQL？

### 上下文

- 依赖 SQL 解析方案（#002）确定 AST 可操作性
- 依赖路由引擎（#004）确定目标物理表名
- 基础 DML/DQL + 分页

---

## Resolution

### 1. 改写引擎架构 + 表名改写：AST 操作 + 重新生成 SQL

在 Druid 解析出的 AST 上直接修改节点，然后用 `SQLUtils.toSQLString(ast)` 重新生成物理 SQL。

**表名改写**：遍历 AST 找到表名节点（`SQLExprTableSource`），调用 `setName(物理表名)` 替换。每个 RouteUnit 对应一组物理表名，改写时按路由结果逐个替换。

```
逻辑 SQL: SELECT * FROM t_order WHERE user_id = 123
路由结果: RouteUnit(ds_0, [t_order_1])
改写后:   SELECT * FROM t_order_1 WHERE user_id = 123
```

**改写流程**：
1. 对每个 RouteUnit，克隆原始 AST（避免互相污染）
2. 遍历 AST，将逻辑表名替换为 RouteUnit 中的物理表名
3. 执行分页改写（见下）
4. 执行 INSERT VALUES 拆分（见下）
5. `SQLUtils.toSQLString()` 重新生成物理 SQL

**不纳入** token 级字符串替换——Druid AST 直接可变，操作精确可靠。

### 2. 分页改写：LIMIT 0, offset+count

分片场景下，用户 `LIMIT offset, count` 意味着跳过 offset 条取 count 条。但每个分片只有部分数据，各分片各自取 count 条归并后不够 count 条。

**改写规则**：每个分片的 LIMIT 改写为 `LIMIT 0, offset + count`。

```
原始 SQL:  SELECT * FROM t_order ORDER BY id LIMIT 20, 10
分片 0:    SELECT * FROM t_order_0 ORDER BY id LIMIT 0, 30
分片 1:    SELECT * FROM t_order_1 ORDER BY id LIMIT 0, 30
```

每个分片取前 30 条（20+10），归并排序后跳过前 20 条取 10 条（由 #008 归并层处理）。

**无 LIMIT 时**：不改写，每个分片取全量数据。

**MySQL LIMIT 两种写法**：Druid 的 `SQLLimit` 对象统一封装 `LIMIT offset, count` 和 `LIMIT count OFFSET offset`，改写时操作 SQLLimit 的 offset/count 字段。

### 3. AVG 改写：不纳入

`AVG(col)` → `SUM(col), COUNT(col)` 的改写超出本次「基础 DML/DQL + 分页」范围。spec 中只做说明（解释为什么 AVG 不能直接归并、正确做法是什么），不做完整设计。

### 4. ORDER BY 改写：不需要

ORDER BY 不需要任何改写，保留原样即可。MySQL 会按 ORDER BY 排序返回结果，每个分片返回的数据已有序，归并层（#008）据此做多路归并排序。

ORDER BY 是分页改写和归并排序的前提条件，但改写引擎不需要修改它。

### 5. 批量 INSERT 的 VALUES 拆分

#004 决定了"路由结果只标记目标数据源，改写引擎自己拆 VALUES"。

**拆分逻辑**（改写引擎负责）：
1. 对批量 INSERT，路由引擎已按行计算出每行的目标数据源
2. 改写引擎根据路由结果，按数据源分组 VALUES 行
3. 每个数据源生成一条物理 INSERT，只含该数据源的行

```
原始 SQL: INSERT INTO t_order (user_id, order_id) VALUES (123, 1), (456, 2)
路由结果: 行0→ds_0.t_order_1, 行1→ds_1.t_order_0
改写后:
  ds_0: INSERT INTO t_order_1 (user_id, order_id) VALUES (123, 1)
  ds_1: INSERT INTO t_order_0 (user_id, order_id) VALUES (456, 2)
```

### 改写引擎的输入输出

**输入**：SQL AST（Druid，#002）+ SQLRouteResult（#004）
**输出**：`List<PhysicalSQL>`，每个 PhysicalSQL 包含目标数据源名 + 物理 SQL 字符串

```java
class PhysicalSQL {
    String dataSourceName;   // 目标数据源
    String sql;               // 改写后的物理 SQL
}
```

### 对后续 ticket 的影响

- **#008 归并算法** → 已解除阻塞（blocker #004 #007 都 resolved）。归并层需要知道原始 LIMIT 的 offset 和 count 来做 skip+take。改写引擎在 SQLRouteResult 或 PhysicalSQL 中需携带原始分页参数，供归并层使用。
- **#009 执行引擎** → 接收 `List<PhysicalSQL>`，在对应数据源上执行。
