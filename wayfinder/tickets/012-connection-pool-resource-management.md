---
id: "012"
title: "连接池与资源管理策略"
type: grilling
status: closed
claimed_by: agent
blocked_by: []
labels: [wayfinder:grilling]
---

## Question

多数据源的连接如何池化和管理？ShardingConnection 的连接缓存与底层连接池的关系是什么？

#001 确定了 ShardingConnection 懒加载 + Map<String, Connection> 缓存复用。#009 确定了连接保持打开直到 close()。现在需要精确设计资源管理策略。

需要决策的设计问题：

1. **底层连接池**：物理 DataSource 是连接池（如 HikariCP）还是裸连接？ShardingConnection 从 DataSource.getConnection() 拿到的连接，实际上是池化连接。ShardingConnection 的 Map 缓存与底层池的关系？
2. **连接释放时机**：ShardingConnection.close() 时遍历 Map 逐个 close 物理连接，连接归还底层池。但如果用户忘了 close ShardingResultSet 或 ShardingStatement，连接会不会泄漏？
3. **Statement/ResultSet 清理**：#009 快速失败时关闭已打开的 ResultSet/Statement。正常流程中，ShardingConnection.close() 是否也需要关闭所有 Statement/ResultSet？
4. **资源泄漏防护**：是否需要弱引用/PhantomReference 机制兜底，还是靠用户正确 close？

### 上下文

- #001 ShardingConnection 懒加载 + Map<String, Connection> 缓存
- #009 连接保持打开直到 close()，快速失败时清理已打开资源
- 以理解原理为主

## Resolution

### 决策

1. **委托底层连接池，会话级复用**：用户配置时提供已池化的 DataSource 实例（如 HikariCP）。ShardingConnection 不自建连接池——它的 `Map<String, Connection>` 缓存的是从 `DataSource.getConnection()` 拿到的池化代理连接。缓存是会话级复用：一个 ShardingConnection 生命周期内对同一数据源只获取一次物理连接并复用；`close()` 时调 `connection.close()` 将连接归还底层池（而非真正关闭 TCP 连接）。
2. **分层跟踪 + close 级联清理**：ShardingConnection 维护 `List<Statement>` 跟踪创建的 ShardingStatement；ShardingStatement 维护 `List<ResultSet>` 跟踪创建的 ShardingResultSet。`close()` 时级联清理：Connection.close() → 关闭所有 Statement → Statement.close() → 关闭所有 ResultSet → 最后 close 物理连接归还池。即使用户忘了 close 中间资源，只要 close 了 Connection，全部资源都能被级联清理。

### 设计细节

#### 连接获取与归还

```java
public class ShardingConnection extends AbstractConnectionAdapter {

    private final Map<String, DataSource> dataSourceMap;
    private final Map<String, Connection> cachedConnections = new HashMap<>();
    private final List<Statement> statements = new ArrayList<>();
    private boolean closed = false;

    /**
     * 获取物理连接（会话级复用）
     * 首次从 DataSource 获取并缓存，后续直接返回缓存的连接
     */
    Connection getConnection(String dataSourceName) throws SQLException {
        assertNotClosed();
        Connection result = cachedConnections.get(dataSourceName);
        if (null == result) {
            result = dataSourceMap.get(dataSourceName).getConnection();
            // #011: 懒传播事务状态
            result.setAutoCommit(autoCommit);
            result.setTransactionIsolation(transactionIsolation);
            cachedConnections.put(dataSourceName, result);
        }
        return result;
    }

    @Override
    public void close() throws SQLException {
        if (closed) return;
        closed = true;
        Collection<SQLException> exceptions = new LinkedList<>();

        // 1. 级联关闭所有 Statement（进而关闭其 ResultSet）
        for (Statement each : statements) {
            try {
                each.close();
            } catch (SQLException ex) {
                exceptions.add(ex);
            }
        }
        statements.clear();

        // 2. 关闭物理连接，归还底层池
        for (Connection each : cachedConnections.values()) {
            try {
                each.close();  // HikariCP 代理连接 → 归还池
            } catch (SQLException ex) {
                exceptions.add(ex);
            }
        }
        cachedConnections.clear();

        throwExceptionIfNecessary(exceptions, "close");
    }
}
```

#### Statement 跟踪与级联清理

```java
public class ShardingPreparedStatement extends AbstractPreparedStatementAdapter {

    private final ShardingConnection connection;
    private final List<ResultSet> resultSets = new ArrayList<>();

    @Override
    public ResultSet executeQuery() throws SQLException {
        // ... 流水线执行（parse→generateKey→route→rewrite→execute） ...
        ShardingResultSet rs = new ShardingResultSet(mergeEngine, ...);
        resultSets.add(rs);
        return rs;
    }

    @Override
    public void close() throws SQLException {
        Collection<SQLException> exceptions = new LinkedList<>();

        // 关闭所有 ResultSet
        for (ResultSet each : resultSets) {
            try {
                each.close();
            } catch (SQLException ex) {
                exceptions.add(ex);
            }
        }
        resultSets.clear();

        // 关闭底层物理 Statement
        for (Statement each : routedStatements) {
            try {
                each.close();
            } catch (SQLException ex) {
                exceptions.add(ex);
            }
        }
        routedStatements.clear();

        throwExceptionIfNecessary(exceptions, "close");
    }
}
```

#### 资源生命周期

```
ShardingConnection (会话级)
  │
  ├─ cachedConnections: Map<String, Connection>
  │    ds_0 → HikariProxyConnection (从池借出，close 时归还)
  │    ds_1 → HikariProxyConnection (从池借出，close 时归还)
  │
  ├─ statements: List<Statement>
  │    ├─ ShardingPreparedStatement #1
  │    │    └─ resultSets: List<ResultSet>
  │    │         └─ ShardingResultSet #1
  │    │              ├─ 物理 ResultSet (ds_0)  ← Statement.close 时关闭
  │    │              └─ 物理 ResultSet (ds_1)  ← Statement.close 时关闭
  │    │
  │    └─ ShardingPreparedStatement #2
  │         └─ resultSets: List<ResultSet>
  │              └─ ShardingResultSet #2
  │
  └─ close() 执行顺序:
       1. 遍历 statements → 逐个 close
            → Statement.close() 遍历 resultSets → 逐个 close
            → Statement.close() 遍历 物理 Statements → 逐个 close
       2. 遍历 cachedConnections → 逐个 close (归还底层池)
```

### 设计论证

- **委托底层连接池的理由**：HikariCP 等连接池已经非常成熟，自建连接池是重复造轮子。ShardingConnection 的职责是分片路由和归并，不是连接池管理。会话级缓存（Map<String, Connection>）解决了"一个逻辑连接内对同一数据源复用物理连接"的需求，close 时归还池即可。
- **分层跟踪 + 级联清理的理由**：与 JDBC 规范一致（Connection.close() 应关闭其创建的 Statement，Statement.close() 应关闭其创建的 ResultSet）。这是 HikariCP、Druid 等池化连接的标准行为。即使用户忘了 close 中间资源，只要 close 了 Connection，全部资源都能被级联清理——这是最重要的防泄漏手段。PhantomReference 等机制复杂且不可靠（GC 时机不确定），对理解原理无增益。

### 不纳入

- **自建连接池**：重复造轮子，委托 HikariCP 等成熟方案。
- **PhantomReference / WeakReference 泄漏检测**：复杂、不可靠，分层跟踪 + 级联清理已覆盖正常场景，底层池的 leakDetectionTimeout 可作兜底。
- **连接泄漏统计与监控**：属于运维功能，非核心原理。
