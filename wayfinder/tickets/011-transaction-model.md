---
id: "011"
title: "事务模型：ShardingConnection 的事务语义"
type: grilling
status: closed
claimed_by: agent
blocked_by: []
labels: [wayfinder:grilling]
---

## Question

ShardingConnection 的事务语义是什么？commit/rollback 如何在多个物理库上工作？

#009 确定了串行执行 + 连接保持打开 + 快速失败。#001 确定了 ShardingConnection 持有 `Map<String, Connection>` 缓存，commit/rollback/close 遍历缓存统一操作。现在需要精确设计事务模型。

需要决策的设计问题：

1. **autoCommit 行为**：用户调 `ShardingConnection.setAutoCommit(false)` 时，如何传播到物理连接？是所有物理连接都设为 autoCommit=false，还是懒设置（首次获取连接时才设）？
2. **commit/rollback 语义**：`ShardingConnection.commit()` 遍历 Map<String, Connection> 逐个 commit。如果 ds_0 commit 成功但 ds_1 commit 失败怎么办？这是部分提交问题——分布式事务已 out of scope，但需要明确 spec 如何描述这个限制。
3. **事务隔离级别**：`setTransactionIsolation()` 如何传播到物理连接？
4. **savepoint**：是否支持 SavePoint？ShardingConnection 的 setSavepoint/rollback(Savepoint) 如何处理？

### 上下文

- #001 ShardingConnection 懒加载 + Map<String, Connection> 缓存
- #009 串行执行 + 连接保持打开 + 快速失败
- 分布式事务（XA/BASE/Saga）已 out of scope，每个物理库是独立的本地事务
- 以理解原理为主

## Resolution

### 决策

1. **autoCommit：懒设置 + 状态记录**：ShardingConnection 记录当前 autoCommit 状态（默认 true）。`setAutoCommit()` 同时更新状态字段和已缓存连接。每次从 DataSource 获取新物理连接时，立即按记录的状态设置 `physicalConn.setAutoCommit(this.autoCommit)`。
2. **commit/rollback：尽力提交 + 聚合异常**：遍历所有物理连接逐个 commit/rollback，捕获异常继续处理剩余连接。全部尝试完后，如果有失败则抛出聚合异常，包含失败列表。明确 spec 声明跨库非原子性限制。
3. **事务隔离级别：与 autoCommit 相同模式**——状态记录 + 懒传播。每次获取新物理连接时按记录的隔离级别设置。
4. **SavePoint：不支持**，`setSavepoint()` / `rollback(Savepoint)` 抛 `SQLFeatureNotSupportedException`。

### 设计细节

#### autoCommit 懒传播

```java
public class ShardingConnection extends AbstractConnectionAdapter {

    private boolean autoCommit = true;  // 记录逻辑状态

    @Override
    public void setAutoCommit(boolean autoCommit) throws SQLException {
        this.autoCommit = autoCommit;
        // 同步更新已缓存的物理连接
        for (Connection each : cachedConnections.values()) {
            each.setAutoCommit(autoCommit);
        }
    }

    @Override
    public boolean getAutoCommit() {
        return autoCommit;
    }

    @Override
    public void commit() throws SQLException {
        // ... 见下文
    }

    /**
     * 获取物理连接（懒加载 + 状态传播）
     */
    Connection getConnection(String dataSourceName) throws SQLException {
        Connection result = cachedConnections.get(dataSourceName);
        if (null == result) {
            result = dataSourceMap.get(dataSourceName).getConnection();
            // 懒传播：新连接继承当前逻辑状态
            result.setAutoCommit(autoCommit);
            result.setTransactionIsolation(transactionIsolation);
            cachedConnections.put(dataSourceName, result);
        }
        return result;
    }
}
```

#### commit / rollback 尽力执行 + 聚合异常

```java
public class ShardingConnection extends AbstractConnectionAdapter {

    @Override
    public void commit() throws SQLException {
        Collection<SQLException> exceptions = new LinkedList<>();
        for (Connection each : cachedConnections.values()) {
            try {
                each.commit();
            } catch (SQLException ex) {
                exceptions.add(ex);  // 捕获，继续提交剩余连接
            }
        }
        throwExceptionIfNecessary(exceptions, "commit");
    }

    @Override
    public void rollback() throws SQLException {
        Collection<SQLException> exceptions = new LinkedList<>();
        for (Connection each : cachedConnections.values()) {
            try {
                each.rollback();
            } catch (SQLException ex) {
                exceptions.add(ex);  // 捕获，继续回滚剩余连接
            }
        }
        throwExceptionIfNecessary(exceptions, "rollback");
    }

    private void throwExceptionIfNecessary(
            Collection<SQLException> exceptions, String operation) throws SQLException {
        if (exceptions.isEmpty()) return;
        SQLException first = exceptions.iterator().next();
        for (SQLException each : exceptions) {
            if (first != each) first.setNextException(each);  // 链式异常
        }
        throw new SQLException(
            "Sharding " + operation + " 部分失败："
            + exceptions.size() + "/" + cachedConnections.size() + " 个物理连接报错。"
            + "已尽力对全部连接执行 " + operation + "，跨库非原子性。",
            first);
    }
}
```

#### 事务隔离级别懒传播

```java
public class ShardingConnection extends AbstractConnectionAdapter {

    private int transactionIsolation = Connection.TRANSACTION_READ_COMMITTED;

    @Override
    public void setTransactionIsolation(int level) throws SQLException {
        this.transactionIsolation = level;
        for (Connection each : cachedConnections.values()) {
            each.setTransactionIsolation(level);
        }
    }

    @Override
    public int getTransactionIsolation() {
        return transactionIsolation;
    }
}
```

#### SavePoint 不支持

```java
public class ShardingConnection extends AbstractConnectionAdapter {

    @Override
    public Savepoint setSavepoint() throws SQLException {
        throw new SQLFeatureNotSupportedException(
            "ShardingConnection 不支持 SavePoint");
    }

    @Override
    public Savepoint setSavepoint(String name) throws SQLException {
        throw new SQLFeatureNotSupportedException(
            "ShardingConnection 不支持 SavePoint");
    }

    @Override
    public void rollback(Savepoint savepoint) throws SQLException {
        throw new SQLFeatureNotSupportedException(
            "ShardingConnection 不支持 SavePoint");
    }
}
```

#### close 遍历清理

```java
public class ShardingConnection extends AbstractConnectionAdapter {

    @Override
    public void close() throws SQLException {
        Collection<SQLException> exceptions = new LinkedList<>();
        for (Connection each : cachedConnections.values()) {
            try {
                each.close();
            } catch (SQLException ex) {
                exceptions.add(ex);
            }
        }
        cachedConnections.clear();
        throwExceptionIfNecessary(exceptions, "close");
    }
}
```

### 事务时序示例

```
用户                          ShardingConnection              物理连接（ds_0, ds_1）
 │                                    │                              │
 │ setAutoCommit(false)                │                              │
 │───────────────────────────────────>│                              │
 │                                    │ autoCommit=false             │
 │                                    │ （Map 空，无物理连接可设）     │
 │                                    │                              │
 │ executeUpdate(INSERT ds_0...)      │                              │
 │───────────────────────────────────>│ getConnection("ds_0")        │
 │                                    │─────────────────────────────>│ ds_0.getConnection()
 │                                    │ ds_0.setAutoCommit(false) ◀──│ （懒传播）
 │                                    │ 执行 INSERT                  │
 │                                    │                              │
 │ executeUpdate(INSERT ds_1...)      │                              │
 │───────────────────────────────────>│ getConnection("ds_1")        │
 │                                    │─────────────────────────────>│ ds_1.getConnection()
 │                                    │ ds_1.setAutoCommit(false) ◀──│ （懒传播）
 │                                    │ 执行 INSERT                  │
 │                                    │                              │
 │ commit()                            │                              │
 │───────────────────────────────────>│ ds_0.commit() ──────────────>│ ✓ 成功
 │                                    │ ds_1.commit() ──────────────>│ ✗ 连接断开！
 │                                    │ 聚合异常                      │
 │ ◀──────────── SQLException ────────│                              │
 │  "1/2 物理连接 commit 失败"          │                              │
 │  "跨库非原子性"                      │                              │
```

### 设计论证

- **懒设置 + 状态记录**的理由：ShardingConnection 的物理连接是懒加载的，调 `setAutoCommit(false)` 时 Map 可能为空。状态记录确保后续获取的连接都能继承正确状态；同时更新已缓存连接覆盖了 Map 非空的场景。两种情况都覆盖，且实现简单。
- **尽力提交 + 聚合异常**的理由：快速失败（首个失败即停止）会让情况更糟——ds_0 已提交无法回滚，剩余库未提交数据丢失，不一致范围更大。尽力提交确保所有库都得到处理，聚合异常让用户知道哪些库失败以便手动恢复。这是无分布式事务下的最佳实践。
- **隔离级别同模式**的理由：隔离级别和 autoCommit 一样是连接级属性，懒加载场景下面临相同的传播问题，同一模式复用。
- **不支持 SavePoint**的理由：SavePoint 是单连接内的部分回滚语义。多物理连接下，一个逻辑 SavePoint 对应多个物理 SavePoint，rollback 到 SavePoint 需要跨库协调——与跨库原子性是同一难题。既然分布式事务已 out of scope，SavePoint 的跨库语义自然也不纳入。直接抛 `SQLFeatureNotSupportedException` 明确告知用户。

### Spec 中的限制声明

Spec 需在事务模型章节明确声明：

> **跨库非原子性限制**：ShardingConnection 的 `commit()`/`rollback()` 对每个物理库独立执行本地事务，**不保证跨库原子性**。如果部分物理库 commit 失败，已成功的库无法自动回滚，用户需从聚合异常中提取失败列表手动处理。如需跨库原子性，应使用 XA 分布式事务（本中间件不纳入）。

### 不纳入

- **XA / 二阶段提交**：out of scope（分布式事务已在 map 中排除）。
- **SavePoint**：跨库语义不明确，复杂度高，对理解原理无增益。
- **事务恢复（recovery）**：部分提交失败后的自动恢复需要事务日志和补偿机制，属于分布式事务范畴，out of scope。
