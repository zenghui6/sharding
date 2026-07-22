---
id: "009"
title: "执行引擎设计：多数据源并发执行模型"
type: grilling
status: resolved
claimed_by: agent
blocked_by: ["001", "004"]
labels: [wayfinder:grilling]
---

## Question

路由改写后的多条物理 SQL 如何在多个数据源上执行？

需要决策的设计问题：

1. **执行模型**：
   - 同步串行执行：简单但慢
   - 线程池并发执行：快但复杂，需要管理线程池和连接
2. **连接管理**：
   - 内存限制模式（MEMORY_STRICTLY）：每个物理连接保持打开，适用于流式归并，但占用连接多
   - 连接限制模式（CONNECTION_STRICTLY）：每条 SQL 执行完立即释放连接，结果存内存，适用于连接数有限
3. **执行结果收集**：多线程执行后如何收集结果？Future + CompletionService？
4. **异常处理**：部分分片执行失败时如何处理？已有结果是否保留？

### 上下文

- 依赖 JDBC 包装架构（#001）确定连接管理层
- 依赖路由引擎（#004）确定执行目标
- 基础 DML/DQL + 分页
- 以理解原理为主

---

## Resolution

### 1. 执行模型：同步串行执行

按顺序逐个执行每条物理 SQL。代码就是一个 for 循环，清晰直观。

```java
List<ResultSet> executeAll(List<PhysicalSQL> sqls, ShardingConnection conn) {
    List<ResultSet> results = new ArrayList<>();
    for (PhysicalSQL sql : sqls) {
        Connection physicalConn = conn.getConnection(sql.dataSourceName);  // #001 懒加载+缓存
        Statement stmt = physicalConn.createStatement();
        ResultSet rs = stmt.executeQuery(sql.sql);
        results.add(rs);
    }
    return results;
}
```

**不纳入**线程池并发执行——对「理解原理」的目标，串行是最清晰的起点，并发是优化而非本质。spec 中说明并发优化方向（线程池 + Future/CompletionService），但不做完整设计。

### 2. 连接管理：保持打开（内存限制模式）

执行完 SQL 后，连接和 Statement 保持打开，ResultSet 也保持打开。这样归并层（#008）可以直接流式读取 ResultSet——用户调 `next()` 时才真正从数据库拉数据。

- **优点**：内存占用低（不需要把结果全部拉到内存），支持 #008 的流式归并（PriorityQueue 多路归并，内存只保持每个分片的当前行）
- **缺点**：占用连接多（所有路由到的分片的连接都保持打开，直到用户遍历完 ResultSet）
- **生命周期**：连接和 Statement 在 `ShardingConnection.close()` 时统一释放（#001 的 Map 缓存遍历关闭）

**不纳入**连接限制模式（立即释放 + 内存存储）——与 #008 的流式归并不兼容。

### 3. 执行结果收集：串行收集 ResultSet 列表

串行执行的结果收集很简单：for 循环中逐个 add 到 List。返回的 `List<ResultSet>` 直接传给 ShardingResultSet（#008）做归并。

```java
// ShardingEngine.execute() 第 4-5 步
List<PhysicalSQL> sqls = rewrite(ast, routes);           // #007 改写
List<ResultSet> results = executeAll(sqls, connection);   // 本 ticket 执行
return new ShardingResultSet(results, ast, offset, count); // #008 归并
```

### 4. 异常处理：快速失败 + 清理已打开资源

任一分片执行失败，立即抛出异常，同时关闭已打开的 ResultSet 和 Statement。已有结果不返回。

```java
List<ResultSet> executeAll(List<PhysicalSQL> sqls, ShardingConnection conn) {
    List<ResultSet> results = new ArrayList<>();
    try {
        for (PhysicalSQL sql : sqls) {
            Connection physicalConn = conn.getConnection(sql.dataSourceName);
            Statement stmt = physicalConn.createStatement();
            ResultSet rs = stmt.executeQuery(sql.sql);
            results.add(rs);
        }
        return results;
    } catch (SQLException e) {
        // 快速失败：关闭已打开的 ResultSet 和 Statement
        for (ResultSet rs : results) {
            try { rs.getStatement().close(); rs.close(); } catch (SQLException ignore) {}
        }
        throw e;  // 向上抛出
    }
}
```

**语义**：对用户来说，要么全部成功，要么失败报错，没有部分成功。

### 执行引擎在流水线中的位置

```
parse → generateKey → route → rewrite → [execute] → merge
                                    #007 ↑        ↑ #008
                                         ↑ 本 ticket
```

**输入**：`List<PhysicalSQL>`（#007 改写引擎产出）+ ShardingConnection（#001）
**输出**：`List<ResultSet>`（传给 #008 ShardingResultSet 归并）

### 对后续 ticket 的影响

- **事务模型（fog）** → 已可锐化。#009 确定了串行执行 + 连接保持打开 + 快速失败。事务语义现在可以精确陈述：ShardingConnection 的 commit/rollback 遍历缓存的 Map<String, Connection> 统一操作，每个物理库是独立的本地事务（无跨库分布式事务，已 out of scope）。迷雾毕业为新 ticket。
- **连接池/资源管理（fog）** → 已可锐化。#009 确定了连接保持打开直到 close()，资源管理策略现在可以精确陈述。迷雾毕业为新 ticket。
