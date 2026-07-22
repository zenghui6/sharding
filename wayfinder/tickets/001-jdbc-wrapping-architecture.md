---
id: "001"
title: "JDBC 包装架构：如何包装 JDBC 4.0+ 接口"
type: grilling
status: resolved
claimed_by: agent
blocked_by: []
labels: [wayfinder:grilling]
---

## Question

设计一个 MySQL 数据分片中间件时，如何包装 JDBC 4.0+ 的 `Connection` / `Statement` / `PreparedStatement` / `ResultSet` 接口？

需要决策的设计问题：

1. **包装模式**：用装饰器模式（Decorator）逐层包装，还是用动态代理（Proxy）统一拦截？两种方式在分片场景下的优劣？
2. **ShardingConnection 的角色**：它管理多个物理数据源的连接，用户拿到的是一个逻辑 Connection。在 SQL 执行流程中，ShardingConnection 如何选择和协调底层物理连接？
3. **Statement 与 PreparedStatement**：分片场景下，一条逻辑 SQL 会被路由到多个物理库执行。如何包装 PreparedStatement 使其对外表现为一次执行，内部实际是多次物理执行？
4. **ResultSet 的归并包装**：多个物理 ResultSet 如何包装成一个逻辑 ResultSet 返回给用户？（此处只需确定包装方式的架构决策，归并的具体算法见 #008）

### 上下文

- 技术栈：Java 8+ / JDBC 4.0+
- 仅 MySQL，基础 DML/DQL
- 以理解原理为主
- 参考实现 ShardingSphere-JDBC 采用装饰器模式，ShardingConnection 持有多个 DataSource

---

## Resolution

### 1. 包装模式：装饰器模式（Decorator）

为每个 JDBC 接口手写具体的包装类：
- `ShardingConnection implements Connection` — 持有多个物理 DataSource
- `ShardingStatement implements Statement` — 持有逻辑 SQL，委托引擎执行
- `ShardingPreparedStatement implements PreparedStatement` — 持有逻辑 SQL + 参数
- `ShardingResultSet implements ResultSet` — 包装多个物理 ResultSet

**理由**：类型安全、IDE 可追踪、调用链清晰。用户读 `ShardingConnection.getConnection()` 就能看到它如何委托到物理连接。动态代理的反射调用链对理解原理是障碍。代价是要手写方法委托（Connection 40+ 方法多数直接转发），但对"理解原理"的目标而言，可读性优先于代码量。

### 2. ShardingConnection 的角色：懒加载 + 连接缓存

**持有物**：`Map<String, DataSource>` — 数据源名到 DataSource 的映射（连接工厂），不预开连接。

**连接获取策略：懒加载**。只有当某条 SQL 被路由到具体物理库时，才从对应 DataSource 取 Connection。

**连接复用：缓存 `Map<String, Connection>`**。首次访问某库时取连接并缓存，后续同库访问复用同一条物理连接。这保证了同一逻辑会话内对同一库的多次操作共享同一物理连接——这是正确事务语义的前提（同库多操作在同一连接上才属于同一物理事务）。

**生命周期**：`commit()` / `rollback()` / `close()` 遍历缓存的 `Map<String, Connection>`，对每条物理连接统一操作。

### 3. Statement / PreparedStatement 包装：分层委托

ShardingPreparedStatement 只做 JDBC 适配（接收 SQL、管理参数、返回包装后的 ResultSet），编排逻辑委托给独立的 `ShardingEngine`：

```java
// ShardingPreparedStatement.execute()
public ResultSet executeQuery() {
    return shardingEngine.execute(sql, parameters);
}

// ShardingEngine.execute() — 短而清晰，每阶段一行+注释
public ResultSet execute(String sql, List<Object> params) {
    SQLStatement ast = parse(sql);                          // 1. 解析 (Druid Parser, 见 #002)
    List<RouteUnit> routes = route(ast, params);            // 2. 路由 (见 #004)
    List<String> sqls = rewrite(ast, routes);               // 3. 改写 (见 #007)
    List<ResultSet> results = executeAll(sqls, routes);     // 4. 执行 (见 #009)
    return new ShardingResultSet(results, ast);             // 5. 归并包装 (见 #008)
}
```

**理由**：JDBC 包装层和分片逻辑解耦。包装层管"对外像 JDBC"，引擎层管"分片怎么算"。编排方法保持短而清晰——每个阶段一行调用+注释，一眼看全流程，同时每个 stage 的细节在各自的类里不膨胀。

### 4. ResultSet 归并包装：直接内联归并逻辑

ShardingResultSet 实现 ResultSet 接口，内部直接持有多个物理 ResultSet 的引用。`next()` 方法内联归并逻辑——根据归并策略（流式/内存/迭代，见 #008）决定从哪个物理 ResultSet 取当前行。**不抽取独立的 MergeEngine 组件**。

**理由**：减少 indirection，归并过程在 `next()` 里直接可见。对"理解原理"的目标，少一层抽象更易读。归并算法本身（流式归并、分页归并、排序归并）作为 #008 的设计内容，实现位置在 ShardingResultSet 内部。

**注意**：归并是惰性的——ShardingEngine 的第 5 步只是创建 ShardingResultSet 并传入物理 ResultSet 列表，实际的归并迭代在用户调用 `next()` 时才发生。

### 对后续 ticket 的影响

- **#008 归并引擎设计** → 需要重新框架为"ShardingResultSet 内的归并算法设计"，归并逻辑的位置从独立组件改为 ShardingResultSet 内联。需更新该 ticket。
- **#009 执行引擎** → ShardingEngine 的第 4 步 `executeAll()` 调用执行引擎，返回物理 ResultSet 列表给 ShardingResultSet 包装。执行引擎的设计需对接这个接口。
- **连接管理**（Not yet specified 中的 fog）→ ShardingConnection 的连接缓存设计已部分触及，但池化策略仍是 fog，待 #009 确定。
