# MySQL 数据分片中间件技术方案

> 本文档描述如何从零构建一个类似 ShardingSphere-JDBC 的 MySQL 数据分片中间件，聚焦单表 DML/DQL + 分页的 SQL 路由与改写，以理解核心设计原理为目的。

---

## 1. 概述

### 1.1 背景与目标

当单库单表的数据量增长到性能瓶颈时，数据分片（Sharding）是常见的水平扩展方案——将数据按分片键分散到多个数据库实例和多个物理表中。然而，分片后的应用层需要同时面对多个物理库表，SQL 的路由、改写、执行、归并逻辑复杂度骤增。

**本中间件的目标**：以 JDBC 包装层的方式，对应用透明地完成分片逻辑。应用面向逻辑库表写 SQL，中间件自动完成解析、路由、改写、执行、归并全流程。

**设计原则**：以理解核心原理为主，不追求工业级完整性。每个设计决策都有明确的理由和取舍论证。

### 1.2 技术栈

| 维度 | 选型 |
|------|------|
| 语言 | Java 8+ |
| 构建 | Maven |
| JDBC | JDBC 4.0+ |
| 数据库 | 仅 MySQL |
| SQL 解析 | Druid SQL Parser |
| 行表达式 | Groovy 脚本引擎 |
| 连接池 | 委托外部（如 HikariCP），不自建 |

### 1.3 设计范围

**纳入范围**：

- 单表 DML（INSERT / UPDATE / DELETE）和 DQL（SELECT）
- 分页查询（LIMIT offset, count）
- 分库分表（可同时分库和分表）
- 精确分片（= / IN）、范围分片（BETWEEN / > / <）、Hint 分片
- 分布式主键生成（Snowflake）
- 多分片结果归并（流式归并排序、迭代拼接）
- 可插拔的算法和主键生成器扩展机制

**不纳入范围**（详见第 10 章）：

- 读写分离、分布式事务（XA / BASE / Saga）、数据加密、影子库、数据库发现 / 高可用
- 跨库 JOIN 及其归并、DDL 路由、多数据库方言抽象
- 聚合函数归并（AVG 等）、绑定表、广播表、复合分片键

### 1.4 核心流水线概览

一条逻辑 SQL 在中间件内部经过 6 个阶段的处理流水线：

```mermaid
flowchart LR
    A["逻辑 SQL"] --> B["parse 解析"]
    B --> C["generateKey 主键生成"]
    C --> D["route 路由"]
    D --> E["rewrite 改写"]
    E --> F["execute 执行"]
    F --> G["merge 归并"]
    G --> H["逻辑 ResultSet"]
```

| 阶段 | 职责 | 输入 | 输出 |
|------|------|------|------|
| parse | SQL 文本 → AST | 逻辑 SQL 字符串 | Druid SQLStatement |
| generateKey | 为 INSERT 生成分布式主键 | SQL AST + TableRule | 注入主键后的 AST |
| route | 计算目标物理库表 | SQL AST + ShardingRule | SQLRouteResult（RouteUnit 列表） |
| rewrite | 逻辑 SQL → 物理 SQL | SQL AST + SQLRouteResult | List&lt;PhysicalSQL&gt; |
| execute | 在物理库上执行 | List&lt;PhysicalSQL&gt; + ShardingConnection | List&lt;ResultSet&gt; |
| merge | 多分片结果归并 | List&lt;ResultSet&gt; + 原始分页参数 | ShardingResultSet |

---

## 2. 整体架构

### 2.1 JDBC 包装架构：装饰器模式

中间件通过装饰器模式包装 JDBC 4.0+ 接口，为每个核心接口提供分片感知的实现：

```mermaid
graph TD
    subgraph JDBC["JDBC 包装层"]
        SC["ShardingConnection<br/>implements Connection"]
        SS["ShardingStatement<br/>implements Statement"]
        SPS["ShardingPreparedStatement<br/>implements PreparedStatement"]
        SRS["ShardingResultSet<br/>implements ResultSet"]
    end

    subgraph Engine["分片引擎层"]
        SE["ShardingEngine<br/>流水线编排"]
    end

    subgraph Physical["物理层"]
        DS["DataSource ds_0 / ds_1"]
        PC["物理 Connection"]
        PS["物理 Statement"]
        PR["物理 ResultSet"]
    end

    SC -->|"createStatement"| SS
    SC -->|"prepareStatement"| SPS
    SS -->|"executeQuery"| SRS
    SPS -->|"委托"| SE
    SE -->|"getConnection"| SC
    SC -->|"懒加载+缓存"| PC
    SE -->|"编排6步流水线"| SE
    PC --> PS
    PS --> PR
    PR -->|"归并"| SRS
```

**选择装饰器模式而非动态代理的理由**：类型安全、IDE 可追踪、调用链清晰。用户读 `ShardingConnection.getConnection()` 就能看到它如何委托到物理连接。动态代理的反射调用链对理解原理是障碍。代价是要手写方法委托（Connection 40+ 方法多数直接转发），但可读性优先于代码量。

### 2.2 核心组件职责

| 组件 | 职责 |
|------|------|
| `ShardingConnection` | 持有 `Map<String, DataSource>`，懒加载物理连接并缓存复用；管理事务和资源生命周期 |
| `ShardingPreparedStatement` | JDBC 适配层——接收 SQL、管理参数、返回包装后的 ResultSet；编排逻辑委托给 ShardingEngine |
| `ShardingEngine` | 流水线编排者——parse → generateKey → route → rewrite → execute → merge，每阶段一行调用 |
| `ShardingResultSet` | 包装多个物理 ResultSet，内联归并逻辑；惰性迭代——用户调 `next()` 时才推进归并 |

### 2.3 ShardingEngine 编排

`ShardingEngine.execute()` 是整个中间件的核心编排方法，短而清晰——每个阶段一行调用加注释：

```java
/**
 * 分片 SQL 执行引擎 — 编排 parse 到 merge 的完整流水线
 *
 * <p>被 ShardingPreparedStatement 调用，负责将一条逻辑 SQL
 * 解析、路由、改写、执行并归并为一个逻辑 ResultSet。</p>
 *
 * @author spec
 * @since 2026-07-21
 */
public class ShardingEngine {

    private final ShardingRule shardingRule;

    /**
     * 执行逻辑 SQL 并返回归并后的逻辑 ResultSet
     *
     * @param sql 逻辑 SQL 文本，不能为空
     * @param params PreparedStatement 参数列表，可为空
     * @param connection ShardingConnection，用于获取物理连接
     * @return 归并后的 ShardingResultSet
     * @throws SQLException 解析、路由、执行过程中出错时抛出
     */
    public ResultSet execute(String sql, List<Object> params, ShardingConnection connection)
            throws SQLException {
        // 1. 解析：SQL 文本 → Druid AST
        SQLStatement ast = parse(sql);

        // 2. 主键生成：为 INSERT 注入分布式主键（仅 INSERT 语句生效）
        generateKey(ast);

        // 3. 路由：AST + 分片规则 → 目标物理库表
        SQLRouteResult routeResult = route(ast, params);

        // 4. 改写：逻辑 AST + 路由结果 → 物理 SQL 列表
        List<PhysicalSQL> physicalSQLs = rewrite(ast, routeResult);

        // 5. 执行：在物理库上执行，收集物理 ResultSet
        List<ResultSet> resultSets = executeAll(physicalSQLs, connection);

        // 6. 归并：多分片 ResultSet → 逻辑 ResultSet（惰性）
        return new ShardingResultSet(resultSets, ast, routeResult);
    }
}
```

---

## 3. SQL 解析引擎

### 3.1 Druid SQL Parser 选型

经过对 Druid Parser、ANTLR + MySQL Grammar、Apache Calcite、手写解析器、ShardingSphere 5.x 自研解析器的对比调研，选择 **Druid SQL Parser** 作为 SQL 解析方案。

| 维度 | Druid Parser | ANTLR + Grammar | Calcite | 手写解析器 |
|------|:---:|:---:|:---:|:---:|
| MySQL DML/DQL 完整度 | 高 | 较高 | 中 | 自定 |
| AST 可操作性 | 高 | 中 | 较高 | 最高 |
| 学习曲线（低=易） | 中低 | 中高 | 高 | 高 |
| 适合理解分片原理 | 是 | 部分 | 否 | 是 |

**选型理由**：

1. **聚焦核心**：Druid Parser 成熟可靠，让设计聚焦于分片核心逻辑（路由 → 改写 → 归并），而非解析器实现细节
2. **AST 直接可变**：AST 节点有完善的 setter，可以直接修改表名和 LIMIT 值后重新生成 SQL，完美匹配改写引擎的需求
3. **低门槛**：`SQLUtils.parseStatements(sql, JdbcConstants.MYSQL)` 一行解析，API 直观
4. **生产验证**：在阿里、美团等大厂生产环境大规模使用

### 3.2 AST 结构

Druid 解析 MySQL SQL 后产出的 AST 核心类层次：

```
SQLStatement
  ├── SQLSelectStatement       ← SELECT 语句
  │     └── SQLSelectQuery
  │           └── SQLSelectQueryBlock
  │                 ├── SQLExprTableSource    ← FROM 子句（表名在这）
  │                 ├── SQLWhereClause        ← WHERE 条件树
  │                 │     └── SQLExpr
  │                 │           ├── SQLBinaryOpExpr  ← = > < >= <= !=
  │                 │           ├── SQLInListExpr     ← IN (...)
  │                 │           └── SQLBetweenExpr    ← BETWEEN ... AND ...
  │                 ├── SQLOrderBy             ← ORDER BY 子句
  │                 └── SQLLimit              ← LIMIT 子句
  ├── SQLInsertStatement       ← INSERT 语句
  │     ├── SQLExprTableSource
  │     ├── List<SQLExpr>      ← 列名列表
  │     └── List<SQLInsertStatement.ValuesClause>  ← VALUES 行
  ├── SQLUpdateStatement       ← UPDATE 语句
  └── SQLDeleteStatement       ← DELETE 语句
```

**关键可操作点**：

- `SQLExprTableSource.setName()` — 替换表名（改写引擎用）
- `SQLLimit.setOffset() / setRowCount()` — 修改分页参数（改写引擎用）
- WHERE 表达式树遍历 — 提取分片键值（路由引擎用）
- INSERT VALUES 遍历 — 提取分片键值（路由引擎用）

### 3.3 解析 API

```java
// 解析 SQL 文本为 AST
List<SQLStatement> statements = SQLUtils.parseStatements(sql, JdbcConstants.MYSQL);
SQLStatement ast = statements.get(0);

// AST 修改后重新生成 SQL 物理文本
String physicalSQL = SQLUtils.toSQLString(ast, JdbcConstants.MYSQL);
```

---

## 4. 分片模型

### 4.1 DataNode 模型

`DataNode` 是最小的物理数据定位单元——一个数据源名 + 一个物理表名：

```java
/**
 * 数据节点 — 表示一个物理库中的一个物理表
 *
 * <p>如 dataSourceName="ds_0", tableName="t_order_1"
 * 表示 ds_0 数据源中的 t_order_1 表。</p>
 *
 * @author spec
 * @since 2026-07-21
 */
public class DataNode {

    /** 物理数据源名，如 "ds_0" */
    private final String dataSourceName;

    /** 物理表名，如 "t_order_1" */
    private final String tableName;

    // 构造器、getter 省略
}
```

一个逻辑表的所有物理节点由 `TableRule` 持有 `List<DataNode>` 表示。例如 `t_order` 分库分表后：

```
t_order → [
    ds_0.t_order_0, ds_0.t_order_1,
    ds_1.t_order_0, ds_1.t_order_1
]
```

### 4.2 分片算法接口

分片算法按条件类型分为三种独立接口。一个算法类可同时实现多个接口（如同时支持精确和范围分片）。

```java
/**
 * 精确分片算法 — 处理 = 和 IN 条件
 *
 * @author spec
 * @since 2026-07-21
 */
public interface PreciseShardingAlgorithm<T extends Comparable<?>>
        extends TypedSPI {

    /**
     * 根据精确分片值计算目标分片
     *
     * @param availableTargets 可用的数据节点列表
     * @param shardingValue 分片键值（= 单值或 IN 多值）
     * @return 目标物理表名
     */
    String doSharding(Collection<DataNode> availableTargets,
                      PreciseShardingValue<T> shardingValue);
}

/**
 * 范围分片算法 — 处理 BETWEEN、>、< 条件
 *
 * @author spec
 * @since 2026-07-21
 */
public interface RangeShardingAlgorithm<T extends Comparable<?>>
        extends TypedSPI {

    /**
     * 根据范围分片值计算目标分片集合
     *
     * @param availableTargets 可用的数据节点列表
     * @param shardingValue 分片键区间
     * @return 目标物理表名集合
     */
    Collection<String> doSharding(Collection<DataNode> availableTargets,
                                   RangeShardingValue<T> shardingValue);
}

/**
 * Hint 分片算法 — 强制路由，值来自 HintManager 而非 SQL
 *
 * @author spec
 * @since 2026-07-21
 */
public interface HintShardingAlgorithm
        extends TypedSPI {

    /**
     * 根据 Hint 值计算目标分片集合
     *
     * @param availableTargets 可用的数据节点列表
     * @param shardingValue Hint 分片值
     * @return 目标物理表名集合
     */
    Collection<String> doSharding(Collection<DataNode> availableTargets,
                                   HintShardingValue shardingValue);
}
```

### 4.3 分片策略

分片策略将分片键列名和算法组合，三种策略类型覆盖不同场景：

```java
/**
 * 标准分片策略 — 分片键列名 + 精确算法（+ 可选范围算法）
 *
 * <p>路由引擎从 SQL WHERE 中提取该列的值，
 * 按条件类型（= / IN / BETWEEN / > / <）调用对应算法。
 * SQL 中无分片键条件时，广播到所有目标。</p>
 *
 * @author spec
 * @since 2026-07-21
 */
public class StandardShardingStrategy implements ShardingStrategy {

    /** 分片键列名 */
    private final String shardingColumn;

    /** = / IN 时调用的精确分片算法 */
    private final PreciseShardingAlgorithm<?> preciseAlgorithm;

    /** BETWEEN / > / < 时调用的范围分片算法（可选） */
    private final RangeShardingAlgorithm<?> rangeAlgorithm;

    // 构造器、getter 省略
}

/**
 * Hint 分片策略 — 不分片键列名，值来自 HintManager
 *
 * @author spec
 * @since 2026-07-21
 */
public class HintShardingStrategy implements ShardingStrategy {

    private final HintShardingAlgorithm hintAlgorithm;
}

/**
 * 无分片策略 — 不路由，广播到所有物理节点
 *
 * @author spec
 * @since 2026-07-21
 */
public class NoneShardingStrategy implements ShardingStrategy {
}
```

### 4.4 ShardingValue

分片值在路由引擎提取后封装为 `ShardingValue` 传给算法：

| 类型 | 字段 | 来源 |
|------|------|------|
| `PreciseShardingValue` | column + value（= 单值）或 values（IN 多值） | WHERE 中 `= / IN` 条件 |
| `RangeShardingValue` | column + lower + upper | WHERE 中 `BETWEEN / > / <` 条件 |
| `HintShardingValue` | column + values | HintManager（ThreadLocal） |

---

## 5. 配置模型

### 5.1 配置格式

以 YAML 为主、Java API 为辅，两者映射到同一套不可变 Java 对象模型。不纳入 Spring Boot Starter。

**YAML 配置示例**：

```yaml
# 数据源定义
dataSources:
  ds_0:
    className: com.mysql.cj.jdbc.Driver
    url: jdbc:mysql://localhost:3306/db_0
    username: root
    password: root
  ds_1:
    className: com.mysql.cj.jdbc.Driver
    url: jdbc:mysql://localhost:3306/db_1
    username: root
    password: root

# 分片规则
shardingRule:
  tables:
    t_order:
      actualDataNodes: ds_${0..1}.t_order_${0..3}
      databaseStrategy:
        standard:
          shardingColumn: user_id
          preciseAlgorithm: MOD
          props: {sharding-count: 2}
      tableStrategy:
        standard:
          shardingColumn: user_id
          preciseAlgorithm: MOD
          props: {sharding-count: 4}
      keyGenerator:
        column: order_id
        type: SNOWFLAKE
        props: {worker-id: 0}
  defaultDatabaseStrategy:
    none: {}
```

**Java API 配置示例**：

```java
ShardingRule rule = ShardingRule.builder()
    .dataSource("ds_0", hikariDs0)
    .dataSource("ds_1", hikariDs1)
    .tableRule(TableRule.builder("t_order")
        .actualDataNodes("ds_${0..1}.t_order_${0..3}")
        .databaseStrategy(new StandardShardingStrategy(
            "user_id", new ModShardingAlgorithm(2), null))
        .tableStrategy(new StandardShardingStrategy(
            "user_id", new ModShardingAlgorithm(4), null))
        .keyGenerator(new SnowflakeKeyGenerator(0))
        .build())
    .build();
```

### 5.2 对象模型

所有配置对象在校验通过后不可变（immutable，所有字段 final），运行时不再校验。

```java
/**
 * 分片规则 — 顶层配置对象，不可变
 *
 * @author spec
 * @since 2026-07-21
 */
public final class ShardingRule {

    /** 数据源名 → DataSource 映射 */
    private final Map<String, DataSource> dataSources;

    /** 逻辑表名 → 表规则 */
    private final Map<String, TableRule> tables;

    /** 默认分库策略（未配置的表使用） */
    private final ShardingStrategy defaultDatabaseStrategy;
}

/**
 * 表规则 — 单张逻辑表的分片配置
 *
 * @author spec
 * @since 2026-07-21
 */
public final class TableRule {

    /** 逻辑表名 */
    private final String logicTable;

    /** 展开后的物理节点列表 */
    private final List<DataNode> actualDataNodes;

    /** 分库策略（可选，用 default） */
    private final ShardingStrategy databaseStrategy;

    /** 分表策略（可选） */
    private final ShardingStrategy tableStrategy;

    /** 主键生成配置 */
    private final KeyGeneratorConfiguration keyGenerator;
}

/**
 * 主键生成器配置
 *
 * @author spec
 * @since 2026-07-21
 */
public final class KeyGeneratorConfiguration {

    /** 主键列名 */
    private final String column;

    /** 类型名（如 SNOWFLAKE）或全限定类名 */
    private final String type;

    /** 算法属性（如 worker-id） */
    private final Properties props;
}
```

### 5.3 行表达式

`ds_${0..1}.t_order_${0..3}` 这种行表达式是配置语法糖，由 Groovy 脚本引擎在配置加载时执行展开：

| 表达式 | Groovy 语义 | 展开结果 |
|--------|------------|---------|
| `${0..1}` | Groovy Range | [0, 1] |
| `${[0,2,4]}` | Groovy List | [0, 2, 4] |
| `ds_${0..1}.t_order_${0..3}` | 笛卡尔积 | 2 × 4 = 8 个 DataNode |

行表达式只在配置加载时执行一次，不影响运行时性能。展开后统一用显式 `List<DataNode>` 存入 TableRule，运行时不再出现行表达式。

### 5.4 配置加载与校验

加载流程采用 fail-fast 策略——全量校验，任一项不通过立即报错：

```mermaid
flowchart TD
    A["YAML 文件"] --> B["YAML 反序列化"]
    B --> C["行表达式展开为 List DataNode"]
    C --> D["策略/算法/KeyGenerator 实例化"]
    D --> E["全量校验 fail-fast"]
    E -->|"校验通过"| F["不可变 ShardingRule"]
    E -->|"校验失败"| G["抛出异常"]
```

**校验项**：

| 校验对象 | 校验规则 |
|----------|---------|
| 数据源 | ShardingRule 中引用的数据源名必须在 `dataSources` 中存在 |
| DataNode | actualDataNodes 不能为空；数据源名必须合法 |
| 分片策略 | StandardShardingStrategy 的 shardingColumn 不能为空；算法实例化成功 |
| 主键生成器 | column 不能为空；KeyGenerator 类型可识别 |
| 行表达式 | 展开后 DataNode 数量 > 0 |

---

## 6. 核心流水线详解

### 6.1 主键生成（generateKey）

#### 6.1.1 为什么需要

分片场景下每个物理库的 `auto_increment` 从 1 开始，不同库会产生重复主键。即使分片键是业务字段（如 `user_id`），主键（如 `order_id`）仍需要全局唯一。中间件提供分布式主键生成能力。

#### 6.1.2 Snowflake 算法

采用 64 位 `long` 型 ID，纯内存计算，无外部依赖：

```
| 1 bit 符号位(0) | 41 bit 时间戳(ms) | 10 bit worker ID | 12 bit 序列号 |
```

| 段 | 位数 | 含义 | 容量 |
|----|:---:|------|------|
| 符号位 | 1 | 固定 0（正数） | - |
| 时间戳 | 41 | 毫秒级时间，相对起始时间 | 约 69 年 |
| worker ID | 10 | 机器标识，配置指定 | 最多 1024 个节点 |
| 序列号 | 12 | 同毫秒内递增 | 每毫秒 4096 个 ID |

**特性**：趋势递增（时间戳在高位），对 B+ 树插入友好；单机每毫秒可生成 4096 个 ID。

#### 6.1.3 时钟回拨处理

检测到当前时间 < 上次生成时间戳时：

- 回拨幅度 ≤ 阈值（如 10ms）：自旋等待追上
- 回拨幅度 > 阈值：直接抛出 `ClockBackwardsException`，拒绝生成

保护数据正确性优先于可用性——报错比生成重复 ID 安全。

#### 6.1.4 生成时机：路由之前

主键生成在路由之前执行——如果主键同时是分片键（如 `order_id` 既是主键又是分片键），必须在路由前生成，否则路由引擎拿不到分片键值。

```java
/**
 * 为 INSERT 语句生成分布式主键并注入 AST
 *
 * <p>检测 INSERT 语句的主键列，如果 VALUES 中主键位置为 null
 * 或占位符未设值，则调用 KeyGenerator 生成并注入。</p>
 *
 * @param ast SQL AST，仅 SQLInsertStatement 会执行生成逻辑
 */
private void generateKey(SQLStatement ast) {
    if (!(ast instanceof SQLInsertStatement)) {
        return;
    }
    SQLInsertStatement insert = (SQLInsertStatement) ast;
    TableRule tableRule = shardingRule.getTableRule(getLogicTableName(insert));
    if (tableRule == null || tableRule.getKeyGenerator() == null) {
        return;
    }

    String keyColumn = tableRule.getKeyGeneratorColumn();
    int columnIndex = findColumnIndex(insert.getColumns(), keyColumn);

    for (ValuesClause values : insert.getValuesList()) {
        if (values.getValue(columnIndex) == null
                || isPlaceholderNotSet(values.getValue(columnIndex))) {
            Comparable<?> generatedKey = tableRule.getKeyGenerator().generateKey();
            values.setValue(columnIndex, new SQLIntegerExpr(generatedKey));
        }
    }
}
```

#### 6.1.5 接口设计

```java
/**
 * 主键生成器接口
 *
 * @author spec
 * @since 2026-07-21
 */
public interface KeyGenerator extends TypedSPI {

    /**
     * 生成全局唯一主键
     *
     * @return 主键值，Snowflake 实现返回 Long
     */
    Comparable<?> generateKey();
}
```

返回 `Comparable<?>` 而非 `Long`——为未来扩展其他类型（如 String）留余地。列名不放在接口里，放在 `TableRule` 配置中。

---

### 6.2 路由引擎（route）

#### 6.2.1 路由结果模型

路由引擎的输出是 `SQLRouteResult`，包含路由类型标志和按数据源分组的目标列表：

```java
/**
 * 路由类型 — 下游引擎据此选择优化策略
 */
public enum RouteType {
    /** 精确路由：SQL 包含分片键条件，路由到部分分片 */
    PRECISE,
    /** 广播路由：SQL 不含分片键条件，路由到所有分片 */
    BROADCAST
}

/**
 * 路由单元 — 一个数据源上的物理表列表
 */
public class RouteUnit {

    /** 物理数据源名，如 "ds_0" */
    private final String dataSourceName;

    /** 该数据源上的物理表名列表，如 ["t_order_0", "t_order_1"] */
    private final List<String> tableNames;
}

/**
 * SQL 路由结果
 */
public class SQLRouteResult {

    /** 显式路由类型标志 */
    private final RouteType routeType;

    /** 按数据源分组的目标列表 */
    private final List<RouteUnit> routeUnits;
}
```

**显式标志的价值**：下游引擎直接读取 `RouteType` 决定优化策略——广播时不需要归并排序（结果无序拼接即可），精确路由 + ORDER BY 时才需要流式归并。

#### 6.2.2 分片键值提取

路由引擎遍历 Druid 的 WHERE 表达式树，针对不同节点类型提取分片键值：

```mermaid
flowchart TD
    A["WHERE 条件树"] --> B{"节点类型?"}
    B -->|"SQLBinaryOpExpr<br/>col = value"| C["PreciseShardingValue<br/>column + value"]
    B -->|"SQLInListExpr<br/>col IN v1,v2,v3"| D["PreciseShardingValue<br/>column + values"]
    B -->|"SQLBetweenExpr<br/>col BETWEEN a AND b"| E["RangeShardingValue<br/>column + lower + upper"]
    B -->|"SQLBinaryOpExpr<br/>col > value"| F["RangeShardingValue<br/>column + lower + inf"]
    B -->|"AND"| G["所有子条件提取，取交集"]
    B -->|"OR 含分片键"| H["退化 BROADCAST"]
    B -->|"无分片键条件"| I["BROADCAST 所有节点"]
    C --> J["调用 PreciseShardingAlgorithm"]
    D --> J
    E --> K["调用 RangeShardingAlgorithm"]
    F --> K
```

#### 6.2.3 精确路由 vs 广播路由

| SQL 包含分片键 | 路由类型 | 行为 |
|:-:|:-:|:--|
| 是（= / IN / BETWEEN / > / <） | PRECISE | 算法计算目标 DataNode |
| 否 | BROADCAST | 所有 DataNode 全部执行 |
| OR 含分片键 | BROADCAST | 无法精确，退化广播 |
| Hint 策略 | PRECISE | 值来自 HintManager，不从 SQL 提取 |
| None 策略 | BROADCAST | 该表不分片，全部执行 |

#### 6.2.4 INSERT 路由

INSERT 语句的分片键在 VALUES 中，不在 WHERE 里。

**单行 INSERT**：

```sql
INSERT INTO t_order (user_id, order_id, status) VALUES (123, 456, 'PAID')
```

1. 从 INSERT 的列列表中找到分片键列的位置（`user_id` 在第 0 位）
2. 从 VALUES 中取对应位置的值（`123`）
3. 构造 `PreciseShardingValue(column="user_id", value=123)`
4. 调用 `PreciseShardingAlgorithm.doSharding()` → 唯一目标 DataNode

INSERT 总是 PRECISE 路由（一条记录只能插到一个分片）。

**批量 INSERT 拆分职责**：

```sql
INSERT INTO t_order (user_id, order_id) VALUES (123, 1), (456, 2)
```

路由引擎按行分别计算目标 DataNode，但 **只标记目标数据源，不拆 VALUES**。拆分由改写引擎负责——路由引擎职责单一，只管"算出目标库表"，不管"怎么拆 SQL"。

---

### 6.3 SQL 改写引擎（rewrite）

#### 6.3.1 改写架构

在 Druid AST 上直接修改节点，然后用 `SQLUtils.toSQLString(ast)` 重新生成物理 SQL。不纳入 token 级字符串替换——Druid AST 直接可变，操作精确可靠。

**改写流程**：

```mermaid
flowchart TD
    A["对每个 RouteUnit"] --> B["克隆原始 AST"]
    B --> C["表名替换<br/>逻辑表名 → 物理表名"]
    C --> D["分页改写<br/>LIMIT 0, offset+count"]
    D --> E["INSERT VALUES 拆分<br/>按数据源分组"]
    E --> F["SQLUtils.toSQLString<br/>重新生成物理 SQL"]
    F --> G["PhysicalSQL"]
```

#### 6.3.2 表名改写

遍历 AST 找到表名节点（`SQLExprTableSource`），调用 `setName(物理表名)` 替换：

```
逻辑 SQL:  SELECT * FROM t_order WHERE user_id = 123
路由结果:  RouteUnit(ds_0, [t_order_1])
改写后:    SELECT * FROM t_order_1 WHERE user_id = 123
```

每个 RouteUnit 对应一组物理表名，改写时克隆原始 AST 后逐个替换，避免互相污染。

#### 6.3.3 分页改写

分片场景下，用户 `LIMIT offset, count` 意味着跳过 offset 条取 count 条。但每个分片只有部分数据，各分片各自取 count 条归并后不够 count 条。

**改写规则**：每个分片的 LIMIT 改写为 `LIMIT 0, offset + count`。

```
原始 SQL:  SELECT * FROM t_order ORDER BY id LIMIT 20, 10
分片 0:    SELECT * FROM t_order_0 ORDER BY id LIMIT 0, 30
分片 1:    SELECT * FROM t_order_1 ORDER BY id LIMIT 0, 30
```

每个分片取前 30 条（20+10），归并排序后跳过前 20 条取 10 条（由归并层处理）。无 LIMIT 时不改写。

#### 6.3.4 ORDER BY 不改写

ORDER BY 保留原样即可。MySQL 会按 ORDER BY 排序返回结果，每个分片返回的数据已有序，归并层据此做多路归并排序。ORDER BY 是分页改写和归并排序的前提条件，但改写引擎不需要修改它。

#### 6.3.5 批量 INSERT VALUES 拆分

路由引擎已按行计算出每行的目标数据源，改写引擎根据路由结果按数据源分组 VALUES 行，每个数据源生成一条物理 INSERT：

```
原始 SQL:  INSERT INTO t_order (user_id, order_id) VALUES (123, 1), (456, 2)
路由结果:  行0 → ds_0.t_order_1, 行1 → ds_1.t_order_0
改写后:
  ds_0:    INSERT INTO t_order_1 (user_id, order_id) VALUES (123, 1)
  ds_1:    INSERT INTO t_order_0 (user_id, order_id) VALUES (456, 2)
```

#### 6.3.6 AVG 不纳入

`AVG(col)` → `SUM(col), COUNT(col)` 的改写超出本次范围。spec 中只做说明：AVG 不能直接归并（各分片的 AVG 算术平均不等于全局 AVG），正确做法是改写为 SUM + COUNT 再在归并层计算，但本次不实现。

#### 6.3.7 输入输出

```java
/**
 * 物理 SQL — 改写引擎的输出单元
 */
public class PhysicalSQL {

    /** 目标数据源名 */
    private final String dataSourceName;

    /** 改写后的物理 SQL 文本 */
    private final String sql;
}
```

**输入**：SQL AST（Druid）+ SQLRouteResult
**输出**：`List<PhysicalSQL>`

---

### 6.4 执行引擎（execute）

#### 6.4.1 执行模型：同步串行

按顺序逐个执行每条物理 SQL。代码就是一个 for 循环，清晰直观。

```java
/**
 * 串行执行所有物理 SQL
 *
 * @param sqls 改写后的物理 SQL 列表
 * @param conn ShardingConnection，用于获取物理连接
 * @return 各分片的物理 ResultSet 列表，传给归并层
 * @throws SQLException 任一分片执行失败时抛出，已打开资源将被清理
 */
List<ResultSet> executeAll(List<PhysicalSQL> sqls, ShardingConnection conn)
        throws SQLException {
    List<ResultSet> results = new ArrayList<>();
    try {
        for (PhysicalSQL sql : sqls) {
            // #001: 懒加载 + 缓存，同库复用同一物理连接
            Connection physicalConn = conn.getConnection(sql.getDataSourceName());
            Statement stmt = physicalConn.createStatement();
            ResultSet rs = stmt.executeQuery(sql.getSql());
            results.add(rs);
        }
        return results;
    } catch (SQLException e) {
        // 快速失败：关闭已打开的 ResultSet 和 Statement
        for (ResultSet rs : results) {
            try {
                rs.getStatement().close();
                rs.close();
            } catch (SQLException ignore) {
                // 清理过程中忽略二次异常
            }
        }
        throw e;
    }
}
```

不纳入线程池并发执行——对理解原理的目标，串行是最清晰的起点，并发是优化而非本质。

#### 6.4.2 连接管理：保持打开（内存限制模式）

执行完 SQL 后，连接、Statement、ResultSet 全部保持打开。归并层可以直接流式读取 ResultSet——用户调 `next()` 时才真正从数据库拉数据。

| 特性 | 说明 |
|------|------|
| 优点 | 内存占用低（不需要全量拉取），支持流式归并 |
| 缺点 | 占用连接多（所有路由到的分片连接都保持打开，直到遍历完 ResultSet） |
| 生命周期 | 连接和 Statement 在 `ShardingConnection.close()` 时统一释放 |

#### 6.4.3 异常处理：快速失败 + 清理

任一分片执行失败，立即抛出异常，同时关闭已打开的 ResultSet 和 Statement。已有结果不返回。对用户来说，要么全部成功，要么失败报错，没有部分成功。

---

### 6.5 归并引擎（merge）

#### 6.5.1 归并策略选择

归并逻辑直接内联在 `ShardingResultSet` 内部，不抽取独立的 MergeEngine 组件。构造时根据 SQL AST 的特征决定策略：

| SQL 特征 | 归并策略 | 原因 |
|----------|---------|------|
| 有 ORDER BY | 流式归并（PriorityQueue 多路归并排序） | 各分片已排序，做多路归并 |
| 无 ORDER BY | 迭代归并（顺序拼接） | 无需排序，直接拼接 |

分页（LIMIT）不是策略选择的依据，而是归并后的后处理（skip + take）。不纳入内存归并——本次范围无聚合函数，无 ORDER BY 时直接迭代拼接即可。

#### 6.5.2 流式归并（有 ORDER BY）

每个分片的 ResultSet 已按 ORDER BY 排序。用 PriorityQueue（堆）做多路归并：

```mermaid
flowchart TD
    A["初始化: 每个 ResultSet next 取第一行"] --> B["全部放入 PriorityQueue"]
    B --> C["堆顶元素 = 当前最小/最大行"]
    C --> D["弹出堆顶作为当前行返回"]
    D --> E["从被弹出的 ResultSet 取下一行"]
    E --> F{"ResultSet 还有数据?"}
    F -->|"是"| B
    F -->|"否"| G["堆中少一路"]
    G --> H{"堆空?"}
    H -->|"否"| C
    H -->|"是"| I["归并结束"]
```

```java
/**
 * 流式归并取下一行
 *
 * @return true 表示还有数据
 */
private boolean streamNext() throws SQLException {
    if (queue.isEmpty()) {
        return false;
    }
    currentRow = queue.poll();
    ResultSet rs = currentRow.getSource();
    if (rs.next()) {
        // 被弹出的 ResultSet 补充下一行到堆中
        queue.offer(new ResultSetRow(rs, orderByColumns));
    }
    return true;
}
```

**关键点**：比较器根据 ORDER BY 的列和方向（ASC/DESC）构建；内存只保持每个分片的当前行，不加载全量数据；惰性——用户调 `next()` 才推进归并。

#### 6.5.3 迭代归并（无 ORDER BY）

顺序遍历各分片 ResultSet，一个取完取下一个：

```java
/**
 * 迭代归并取下一行
 *
 * @return true 表示还有数据
 */
private boolean iterationNext() throws SQLException {
    while (currentRsIndex < physicalResultSets.size()) {
        if (physicalResultSets.get(currentRsIndex).next()) {
            return true;
        }
        currentRsIndex++;
    }
    return false;
}
```

#### 6.5.4 分页归并：skip + take

无论流式归并还是迭代归并，归并后的结果如果带原始 LIMIT，需要跳过 offset 条取 count 条。在 `next()` 中加一层计数器：

```java
/** 已跳过的行数 */
private int skippedCount = 0;

/** 已返回的行数 */
private int returnedCount = 0;

/** 原始 LIMIT 的 offset */
private final int offset;

/** 原始 LIMIT 的 count */
private final int count;

/**
 * 归并后的 next() — skip + take 逻辑包裹 mergeNext()
 */
@Override
public boolean next() throws SQLException {
    // 先跳过 offset 行
    while (skippedCount < offset) {
        if (!mergeNext()) {
            return false;
        }
        skippedCount++;
    }
    // 已跳过够，开始返回，最多 count 条
    if (returnedCount >= count) {
        return false;
    }
    boolean hasMore = mergeNext();
    if (hasMore) {
        returnedCount++;
    }
    return hasMore;
}
```

无 LIMIT 时 offset=0, count=∞，skip+take 不生效。

#### 6.5.5 ShardingResultSet 整体结构

```java
/**
 * 分片结果集 — 包装多个物理 ResultSet，内联归并逻辑
 *
 * <p>归并是惰性的——ShardingEngine 只负责创建 ShardingResultSet
 * 并传入物理 ResultSet 列表，实际归并迭代在用户调 next() 时发生。</p>
 *
 * @author spec
 * @since 2026-07-21
 */
public class ShardingResultSet implements ResultSet {

    /** 各分片的物理 ResultSet */
    private final List<ResultSet> physicalResultSets;

    /** 归并策略：STREAM（有 ORDER BY）或 ITERATION（无） */
    private final MergeStrategy strategy;

    /** 流式归并状态：按 ORDER BY 列比较的优先队列 */
    private PriorityQueue<ResultSetRow> queue;

    /** 迭代归并状态：当前遍历到的分片索引 */
    private int currentRsIndex;

    /** 分页状态 */
    private final int offset;
    private final int count;
    private int skippedCount;
    private int returnedCount;

    /**
     * 构造时根据 AST 特征选择归并策略
     *
     * @param results 物理 ResultSet 列表
     * @param ast 原始 SQL 的 AST，用于判断有无 ORDER BY
     * @param routeResult 路由结果，携带原始分页参数
     */
    public ShardingResultSet(List<ResultSet> results, SQLStatement ast,
                             SQLRouteResult routeResult) {
        this.physicalResultSets = results;
        this.offset = extractOffset(ast);
        this.count = extractCount(ast);
        this.strategy = hasOrderBy(ast) ? MergeStrategy.STREAM : MergeStrategy.ITERATION;
        // 初始化对应策略的状态
    }

    /**
     * mergeNext — 委托给当前策略的 next() 实现
     */
    private boolean mergeNext() throws SQLException {
        return strategy == MergeStrategy.STREAM ? streamNext() : iterationNext();
    }
}
```

---

## 7. 运行时管理

### 7.1 事务模型

#### 7.1.1 跨库非原子性限制

> **重要限制**：`ShardingConnection` 的 `commit()` / `rollback()` 对每个物理库独立执行本地事务，**不保证跨库原子性**。如果部分物理库 commit 失败，已成功的库无法自动回滚，用户需从聚合异常中提取失败列表手动处理。如需跨库原子性，应使用 XA 分布式事务（本中间件不纳入）。

#### 7.1.2 autoCommit 懒设置 + 状态记录

`ShardingConnection` 记录当前 autoCommit 状态（默认 true）。`setAutoCommit()` 同时更新状态字段和已缓存连接。每次从 DataSource 获取新物理连接时，立即按记录的状态设置——这覆盖了"用户在执行任何 SQL 前就调 `setAutoCommit(false)`，此时 Map 为空"的场景。

```java
public class ShardingConnection extends AbstractConnectionAdapter {

    /** 记录逻辑 autoCommit 状态 */
    private boolean autoCommit = true;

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

#### 7.1.3 commit / rollback 尽力执行 + 聚合异常

遍历所有物理连接逐个 commit/rollback，捕获异常继续处理剩余连接。全部尝试完后，如果有失败则抛出链式聚合异常：

```java
@Override
public void commit() throws SQLException {
    Collection<SQLException> exceptions = new LinkedList<>();
    for (Connection each : cachedConnections.values()) {
        try {
            each.commit();
        } catch (SQLException ex) {
            // 捕获异常，继续提交剩余连接
            exceptions.add(ex);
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
            exceptions.add(ex);
        }
    }
    throwExceptionIfNecessary(exceptions, "rollback");
}

/**
 * 聚合异常处理 — 将多个异常链式串联后抛出
 */
private void throwExceptionIfNecessary(Collection<SQLException> exceptions,
                                        String operation) throws SQLException {
    if (exceptions.isEmpty()) {
        return;
    }
    SQLException first = exceptions.iterator().next();
    for (SQLException each : exceptions) {
        if (first != each) {
            first.setNextException(each);
        }
    }
    throw new SQLException(
        "Sharding " + operation + " 部分失败: "
        + exceptions.size() + "/" + cachedConnections.size()
        + " 个物理连接报错, 跨库非原子性", first);
}
```

**尽力提交而非快速失败的理由**：快速失败（首个失败即停止）会让情况更糟——ds_0 已提交无法回滚，剩余库未提交数据丢失，不一致范围更大。尽力提交确保所有库都得到处理，聚合异常让用户知道哪些库失败以便手动恢复。

#### 7.1.4 事务隔离级别

与 autoCommit 相同的模式——状态记录 + 懒传播：

```java
/** 默认隔离级别 */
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
```

#### 7.1.5 SavePoint 不支持

SavePoint 是单连接内的部分回滚语义。多物理连接下，一个逻辑 SavePoint 对应多个物理 SavePoint，rollback 到 SavePoint 需要跨库协调——与跨库原子性是同一难题。既然分布式事务已 out of scope，SavePoint 的跨库语义自然也不纳入：

```java
@Override
public Savepoint setSavepoint() throws SQLException {
    throw new SQLFeatureNotSupportedException("ShardingConnection 不支持 SavePoint");
}

@Override
public Savepoint setSavepoint(String name) throws SQLException {
    throw new SQLFeatureNotSupportedException("ShardingConnection 不支持 SavePoint");
}

@Override
public void rollback(Savepoint savepoint) throws SQLException {
    throw new SQLFeatureNotSupportedException("ShardingConnection 不支持 SavePoint");
}
```

#### 7.1.6 事务时序示例

```mermaid
sequenceDiagram
    participant U as 用户
    participant SC as ShardingConnection
    participant D0 as ds_0 物理连接
    participant D1 as ds_1 物理连接

    U->>SC: setAutoCommit(false)
    Note over SC: 记录 autoCommit=false<br/>Map 空，无物理连接可设

    U->>SC: executeUpdate INSERT ds_0...
    SC->>D0: getConnection()
    SC->>D0: setAutoCommit(false)
    Note over D0: 懒传播
    SC->>D0: 执行 INSERT

    U->>SC: executeUpdate INSERT ds_1...
    SC->>D1: getConnection()
    SC->>D1: setAutoCommit(false)
    Note over D1: 懒传播
    SC->>D1: 执行 INSERT

    U->>SC: commit()
    SC->>D0: commit()
    D0-->>SC: 成功
    SC->>D1: commit()
    D1-->>SC: 连接断开!
    SC-->>U: SQLException 1/2 commit 失败 跨库非原子性
```

---

### 7.2 连接池与资源管理

#### 7.2.1 委托底层连接池，会话级复用

ShardingConnection 不自建连接池——用户配置时提供已池化的 DataSource 实例（如 HikariCP）。`Map<String, Connection>` 缓存的是从 `DataSource.getConnection()` 拿到的池化代理连接。

```mermaid
graph TD
    subgraph Config["用户配置"]
        DS0["HikariDataSource ds_0"]
        DS1["HikariDataSource ds_1"]
    end

    subgraph SC["ShardingConnection 内部"]
        CACHE["Map String-Connection cachedConnections"]
        CACHE -->|"ds_0"| HPC0["HikariProxyConnection"]
        CACHE -->|"ds_1"| HPC1["HikariProxyConnection"]
    end

    DS0 -->|"getConnection 首次"| HPC0
    DS1 -->|"getConnection 首次"| HPC1
    HPC0 -.->|"close 归还池"| DS0
    HPC1 -.->|"close 归还池"| DS1
```

**会话级复用**：一个 ShardingConnection 生命周期内对同一数据源只获取一次物理连接并复用；`close()` 时调 `connection.close()` 将连接归还底层池（而非真正关闭 TCP 连接）。

#### 7.2.2 分层跟踪 + close 级联清理

ShardingConnection 维护 `List<Statement>` 跟踪创建的 ShardingStatement；ShardingStatement 维护 `List<ResultSet>` 跟踪创建的 ShardingResultSet。`close()` 时级联清理——即使用户忘了 close 中间资源，只要 close 了 Connection，全部资源都能被清理。

```mermaid
graph TD
    SC["ShardingConnection"] -->|"跟踪"| S1["ShardingPreparedStatement #1"]
    SC -->|"跟踪"| S2["ShardingPreparedStatement #2"]
    S1 -->|"跟踪"| RS1["ShardingResultSet #1"]
    S1 -->|"跟踪"| RS2["ShardingResultSet #2"]
    S2 -->|"跟踪"| RS3["ShardingResultSet #3"]

    SC -->|"close 执行顺序"| STEP1["1. 遍历关闭所有 Statement"]
    STEP1 --> STEP2["Statement.close 遍历关闭其 ResultSet"]
    STEP2 --> STEP3["Statement.close 关闭物理 Statement"]
    STEP3 --> STEP4["2. 遍历关闭物理连接 归还池"]
```

**close 级联实现**：

```java
public class ShardingConnection extends AbstractConnectionAdapter {

    /** 跟踪此连接创建的所有 Statement */
    private final List<Statement> statements = new ArrayList<>();

    @Override
    public void close() throws SQLException {
        if (closed) {
            return;
        }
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

**理由**：与 JDBC 规范一致（Connection.close() 应关闭其创建的 Statement），是 HikariCP、Druid 等池化连接的标准行为。不纳入 PhantomReference / WeakReference 泄漏检测——复杂且不可靠（GC 时机不确定），分层跟踪 + 级联清理已覆盖正常场景，底层池的 leakDetectionTimeout 可作兜底。

---

## 8. 扩展机制

### 8.1 TypedSPI 统一接口

分片算法和主键生成器都是可插拔扩展，共享相同的加载和注入机制。统一接口 `TypedSPI` 承载类型注册和属性注入能力：

```java
/**
 * 可插拔 SPI 基接口 — 所有分片算法和主键生成器的父接口
 *
 * <p>提供类型注册（getType）和属性注入（init）的统一机制，
 * 由 TypedSPIRegistry 负责实例化和初始化。</p>
 *
 * @author spec
 * @since 2026-07-21
 */
public interface TypedSPI {

    /**
     * 内置实现的类型名，如 "MOD"、"SNOWFLAKE"
     *
     * @return 类型名，自定义实现返回 null（只能通过全限定类名使用）
     */
    String getType();

    /**
     * 系统在实例化后调用，注入配置中的 props
     *
     * @param props 配置属性，如 {"sharding-count": 4}
     */
    default void init(Properties props) {
    }
}
```

### 8.2 混合加载方式

| 配置方式 | 加载方式 | 场景 |
|----------|---------|------|
| YAML 配置 | 类型名查注册表 / 全限定类名 + 反射实例化 | 声明式配置 |
| Java API 配置 | 用户直接 new 实例传进去 | 编程式配置，类型安全 |

两种方式各自最优——YAML 是声明式配置，天然适合字符串形式的类型名/类名；Java API 是编程式配置，直接传实例最自然且类型安全。强制统一反而别扭。

### 8.3 类型注册表

系统内置一个 `Map<String, Class>` 类型注册表，类型名映射到实现类。配置加载时先查注册表，找到则实例化；找不到则当作全限定类名用反射加载：

```java
/**
 * SPI 注册表 — 类型名到实现类的映射 + 实例化
 *
 * @author spec
 * @since 2026-07-21
 */
public final class TypedSPIRegistry {

    private static final Map<Class<?>, Map<String, Class<?>>> REGISTRY = new HashMap<>();

    static {
        // 注册内置分片算法
        register(PreciseShardingAlgorithm.class, "MOD", ModShardingAlgorithm.class);
        register(PreciseShardingAlgorithm.class, "HASH_MOD", HashModShardingAlgorithm.class);
        register(PreciseShardingAlgorithm.class, "INLINE", InlineShardingAlgorithm.class);
        // 注册内置主键生成器
        register(KeyGenerator.class, "SNOWFLAKE", SnowflakeKeyGenerator.class);
    }

    /**
     * 加载算法/生成器实例
     *
     * @param spiClass   接口类型
     * @param typeOrName 类型名（查注册表）或全限定类名（反射加载）
     * @param props      属性，实例化后通过 init() 注入
     * @return 已 init 的实例
     */
    @SuppressWarnings("unchecked")
    public static <T extends TypedSPI> T newInstance(
            Class<T> spiClass, String typeOrName, Properties props) {
        Class<?> implClass = REGISTRY
                .getOrDefault(spiClass, Collections.emptyMap())
                .get(typeOrName);
        if (implClass == null) {
            // 不是内置类型名，尝试当全限定类名反射加载
            try {
                implClass = Class.forName(typeOrName);
            } catch (ClassNotFoundException e) {
                throw new IllegalArgumentException(
                    "无法加载 SPI 实现: " + typeOrName, e);
            }
        }
        try {
            T instance = (T) implClass.getDeclaredConstructor().newInstance();
            instance.init(props);
            return instance;
        } catch (Exception e) {
            throw new IllegalArgumentException(
                "无法实例化 SPI 实现: " + typeOrName, e);
        }
    }
}
```

### 8.4 内置实现

| 类型名 | 接口 | 说明 | props |
|--------|------|------|-------|
| `MOD` | PreciseShardingAlgorithm | 取模分片，`value % sharding-count` → 目标分片 | `sharding-count` |
| `HASH_MOD` | PreciseShardingAlgorithm | 先 hash 再取模，适用于字符串分片键 | `sharding-count` |
| `INLINE` | PreciseShardingAlgorithm | Groovy 行表达式计算目标分片 | `algorithm-expression` |
| `SNOWFLAKE` | KeyGenerator | 雪花算法主键生成 | `worker-id` |

**内置实现示例（取模分片）**：

```java
/**
 * 取模分片算法 — value % sharding-count 计算目标分片
 *
 * @author spec
 * @since 2026-07-21
 */
public class ModShardingAlgorithm implements PreciseShardingAlgorithm<Long> {

    private int shardingCount;

    @Override
    public String getType() {
        return "MOD";
    }

    @Override
    public void init(Properties props) {
        shardingCount = Integer.parseInt(props.getProperty("sharding-count"));
    }

    @Override
    public String doSharding(Collection<DataNode> availableTargets,
                             PreciseShardingValue<Long> shardingValue) {
        long value = shardingValue.getValue();
        int index = (int) (value % shardingCount);
        return new ArrayList<>(availableTargets).get(index);
    }
}
```

### 8.5 配置加载流程

```mermaid
flowchart TD
    A["YAML 配置"] --> B["读到 typeOrName + props"]
    B --> C["TypedSPIRegistry.newInstance"]
    C --> D{"查注册表命中?"}
    D -->|"是"| E["反射 new 内置实现类"]
    D -->|"否"| F["Class.forName 全限定类名"]
    F --> G["反射 new 自定义实现类"]
    E --> H["instance.init(props)"]
    G --> H
    H --> I["已初始化的算法/生成器实例"]

    J["Java API 配置"] --> K["用户直接 new 实例"]
    K --> I
```

---

## 9. 端到端示例

### 9.1 配置

```yaml
dataSources:
  ds_0: {className: com.mysql.cj.jdbc.Driver, url: jdbc:mysql://localhost:3306/db_0}
  ds_1: {className: com.mysql.cj.jdbc.Driver, url: jdbc:mysql://localhost:3306/db_1}

shardingRule:
  tables:
    t_order:
      actualDataNodes: ds_${0..1}.t_order_${0..3}
      databaseStrategy:
        standard:
          shardingColumn: user_id
          preciseAlgorithm: MOD
          props: {sharding-count: 2}
      tableStrategy:
        standard:
          shardingColumn: user_id
          preciseAlgorithm: MOD
          props: {sharding-count: 4}
      keyGenerator:
        column: order_id
        type: SNOWFLAKE
        props: {worker-id: 0}
```

展开后 `t_order` 有 8 个物理节点：`ds_0.t_order_0` ~ `ds_1.t_order_3`。

### 9.2 INSERT 流程

**用户执行**：

```java
Connection conn = shardingDataSource.getConnection();
PreparedStatement ps = conn.prepareStatement(
    "INSERT INTO t_order (user_id, order_id, status) VALUES (?, ?, ?)");
ps.setLong(1, 123L);
ps.setLong(2, 0L);  // 占位，由中间件生成
ps.setString(3, "PAID");
ps.executeUpdate();
```

**流水线执行**：

```mermaid
sequenceDiagram
    participant U as 用户
    participant SPS as ShardingPreparedStatement
    participant SE as ShardingEngine
    participant D0 as ds_0

    U->>SPS: executeUpdate
    SPS->>SE: execute(sql, params=[123, 0, PAID])

    Note over SE: 1. parse: SQL 文本 → Druid AST
    Note over SE: 2. generateKey: order_id 列为占位符<br/>→ Snowflake 生成 1763536800000123456<br/>→ 注入 AST VALUES
    Note over SE: 3. route: user_id=123<br/>分库: 123 % 2 = 1 → ds_1<br/>分表: 123 % 4 = 3 → t_order_3<br/>→ RouteUnit(ds_1, [t_order_3]) PRECISE
    Note over SE: 4. rewrite: t_order → t_order_3<br/>→ PhysicalSQL(ds_1, INSERT INTO t_order_3 ...)
    SE->>D0: getConnection(ds_1)
    Note over D0: 懒加载从 HikariCP 获取连接
    SE->>D0: executeUpdate(物理 INSERT)
    D0-->>SE: 1 row affected
    SE-->>SPS: updateCount=1
    SPS-->>U: executeUpdate 返回 1
```

### 9.3 SELECT + 分页流程

**用户执行**：

```java
Connection conn = shardingDataSource.getConnection();
PreparedStatement ps = conn.prepareStatement(
    "SELECT * FROM t_order WHERE user_id IN (123, 456) ORDER BY order_id LIMIT 10, 5");
ResultSet rs = ps.executeQuery();
while (rs.next()) {
    System.out.println(rs.getLong("order_id"));
}
```

**流水线执行**：

```mermaid
sequenceDiagram
    participant U as 用户
    participant SPS as ShardingPreparedStatement
    participant SE as ShardingEngine
    participant D0 as ds_0
    participant D1 as ds_1

    U->>SPS: executeQuery
    SPS->>SE: execute(sql, params=[])

    Note over SE: 1. parse: SQL 文本 → Druid AST
    Note over SE: 2. generateKey: 非 INSERT 跳过
    Note over SE: 3. route: user_id IN (123, 456)<br/>123: 库1表3, 456: 库0表0<br/>→ RouteUnit(ds_0, [t_order_0])<br/>→ RouteUnit(ds_1, [t_order_3])<br/>PRECISE
    Note over SE: 4. rewrite: LIMIT 10,5 → LIMIT 0,15<br/>t_order → t_order_0 / t_order_3
    SE->>D0: executeQuery(SELECT * FROM t_order_0 ORDER BY order_id LIMIT 0, 15)
    SE->>D1: executeQuery(SELECT * FROM t_order_3 ORDER BY order_id LIMIT 0, 15)
    D0-->>SE: ResultSet (15 rows sorted)
    D1-->>SE: ResultSet (15 rows sorted)
    Note over SE: 5. merge: 有 ORDER BY → 流式归并<br/>PriorityQueue 按 order_id 排序<br/>skip 10 + take 5
    SE-->>SPS: ShardingResultSet

    loop rs.next() x5
        U->>SPS: rs.next()
        Note over SPS: skip 前 10 行<br/>返回第 11-15 行
        SPS-->>U: 当前行数据
    end
    U->>SPS: rs.next()
    Note over SPS: returnedCount=5 >= count=5
    SPS-->>U: false
```

### 9.4 广播查询流程

**用户执行**（无分片键条件）：

```sql
SELECT * FROM t_order WHERE status = 'PAID' ORDER BY create_time DESC LIMIT 0, 20
```

```mermaid
flowchart TD
    A["SELECT 无分片键条件"] --> B["route: BROADCAST"]
    B --> C["8 个物理节点全部执行"]
    C --> D["rewrite: 每个分片 LIMIT 0,20"]
    D --> E["execute: 串行执行 8 条物理 SQL"]
    E --> F["merge: 有 ORDER BY 流式归并"]
    F --> G["8 路 PriorityQueue 归并排序"]
    G --> H["skip 0 + take 20"]
    H --> I["返回 20 行"]
```

---

## 10. 限制与范围

### 10.1 已知限制

| 限制 | 说明 | 影响 |
|------|------|------|
| 跨库非原子性 | commit/rollback 对每个物理库独立执行，部分失败时已成功的库无法自动回滚 | 多库写入需用户从聚合异常中手动处理 |
| 无 SavePoint | ShardingConnection 不支持 setSavepoint / rollback(Savepoint) | 使用 SavePoint 的代码需适配 |
| 串行执行 | 物理 SQL 逐个执行，非并发 | 多分片查询延迟为各分片延迟之和 |
| 连接占用 | 流式归并模式下所有分片连接保持打开直到遍历完 | 高并发场景连接数压力大 |
| OR 退化广播 | WHERE 中 OR 含分片键时无法精确路由，退化为全分片广播 | 性能下降，无正确性问题 |
| 无 AVG 归并 | AVG 不能直接归并，需改写为 SUM + COUNT | 使用 AVG 的查询结果不正确 |
| 内存元数据 | INSERT 路由需要列名→列序查找，依赖表元数据缓存 | 首次访问时需加载元数据 |

### 10.2 不纳入范围

以下功能明确不在本中间件的设计范围内：

| 功能 | 排除理由 |
|------|---------|
| 读写分离 | 聚焦分片核心逻辑，读写分离是正交特性 |
| 分布式事务（XA / BASE / Saga） | 复杂度过高，与理解分片原理的目标不符 |
| 数据加密 | 属于安全特性，与分片逻辑正交 |
| 影子库 | 属于压测特性，与分片逻辑正交 |
| 数据库发现 / 高可用 | 属于运维特性，与分片逻辑正交 |
| 跨库 JOIN 及其归并 | 复杂度过高，单表场景已覆盖核心原理 |
| DDL 路由 | DDL 需要跨库一致性，属于分布式 DDL 范畴 |
| 多数据库方言抽象 | 仅支持 MySQL，避免方言适配的复杂度 |
| 绑定表 | 主要价值是跨表 JOIN 同库路由，跨库 JOIN 已排除 |
| 广播表 | 单表查询场景用处不大 |
| 复合分片键 | 多分片键的交叉路由复杂度高，单分片键已覆盖核心原理 |
| 聚合函数归并 | AVG/SUM/COUNT/MAX/MIN 的归并超出基础 DML/DQL 范围 |
| Spring Boot Starter | 以理解原理为主，不追求框架集成 |
| 自建连接池 | 委托 HikariCP 等成熟方案 |
| PhantomReference 泄漏检测 | 分层跟踪 + 级联清理已覆盖，底层池兜底 |
| 线程池并发执行 | 串行是最清晰的起点，并发是优化而非本质 |

