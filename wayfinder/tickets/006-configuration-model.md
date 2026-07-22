---
id: "006"
title: "配置模型设计：分片规则如何配置和加载"
type: grilling
status: resolved
claimed_by: agent
blocked_by: ["003"]
labels: [wayfinder:grilling]
---

## Question

分片规则如何配置和加载？

需要决策的设计问题：

1. **配置格式**：YAML / Java API / Spring Boot Starter？以哪种为主？（以理解原理为主，可能 YAML + Java API 即可）
2. **配置数据结构**：
   - `ShardingRule`（全局规则）
   - `TableRule`（表级规则：逻辑表名、实际数据节点、分库策略、分表策略）
   - `DataNode`（数据节点：数据源名.物理表名）
   - 这些结构如何组织？
3. **DataNode 行表达式**：如 `ds_${0..1}.t_order_${0..3}` 的行表达式语法，是否纳入？还是用显式列表？
4. **配置加载与校验**：配置加载后如何校验合法性（如分片键必须存在、数据节点不能为空等）？

### 上下文

- 依赖分片策略模型（#003）确定策略和算法的配置结构
- 以理解原理为主，不追求 Spring Boot 集成

---

## Resolution

### 1. 配置格式：YAML 为主 + Java API 为辅

- **YAML**：声明式配置，用户写 `sharding.yaml` 描述数据源和分片规则
- **Java API**：Builder 模式，用于编程式配置和测试
- **不纳入** Spring Boot Starter（以理解原理为主）
- 内部统一用 Java 对象模型，YAML 和 Java API 都映射到同一套对象

### 2. 配置数据结构

**YAML 格式**：
```yaml
# 数据源定义
dataSources:
  ds_0: {className: com.mysql.cj.jdbc.Driver, url: jdbc:mysql://...}
  ds_1: {className: com.mysql.cj.jdbc.Driver, url: jdbc:mysql://...}

# 分片规则
shardingRule:
  tables:
    t_order:                                # 逻辑表名
      actualDataNodes: ds_${0..1}.t_order_${0..3}   # 行表达式，展开为 DataNode 列表
      databaseStrategy:                     # 分库策略
        standard:
          shardingColumn: user_id
          preciseAlgorithm: com.example.MyModShardingAlgorithm
      tableStrategy:                        # 分表策略
        standard:
          shardingColumn: user_id
          preciseAlgorithm: com.example.MyModShardingAlgorithm
      keyGenerator:                         # 主键生成器
        column: order_id
        type: SNOWFLAKE
        props: {worker-id: 0}
  defaultDatabaseStrategy:                  # 默认分库策略（未配置的表用）
    none: {}
```

**Java 对象模型**（不可变）：
```java
ShardingRule {
    Map<String, DataSource> dataSources;
    Map<String, TableRule> tables;            // 逻辑表名 → 表规则
    ShardingStrategy defaultDatabaseStrategy; // 默认分库策略
}

TableRule {
    String logicTable;                        // 逻辑表名
    List<DataNode> actualDataNodes;           // 展开后的物理节点列表
    ShardingStrategy databaseStrategy;        // 分库策略（可选，用 default）
    ShardingStrategy tableStrategy;           // 分表策略（可选）
    KeyGeneratorConfiguration keyGenerator;   // 主键生成配置
}

DataNode {
    String dataSourceName;                    // 物理数据源名
    String tableName;                          // 物理表名
}

KeyGeneratorConfiguration {
    String column;                             // 主键列名
    String type;                               // 类型名（如 SNOWFLAKE）
    Properties props;                          // 算法属性（如 worker-id）
}
```

### 3. 行表达式语法：Groovy 表达式

`${}` 内放 Groovy 代码片段，由 Groovy 脚本引擎执行展开：
- `${0..1}` → Groovy Range → [0, 1]
- `${[0,2,4]}` → Groovy List → [0, 2, 4]
- 多个 `${}` 做笛卡尔积：`ds_${0..1}.t_order_${0..3}` → 2×4 = 8 个 DataNode

**依赖**：引入 `groovy` 库（`org.codehaus.groovy:groovy`）。行表达式只在配置加载时执行一次，不影响运行时性能。

**展开时机**：配置加载时展开为显式 `List<DataNode>`，存入 TableRule。运行时统一用显式列表，行表达式不再出现。

### 4. 配置加载与校验：fail-fast + 不可变对象

**加载流程**：
1. YAML 反序列化为配置对象
2. 行表达式展开为显式 DataNode 列表（Groovy 执行）
3. 策略/算法/KeyGenerator 实例化（见 #010）
4. **全量校验**（fail-fast）

**校验项**：
- **数据源**：ShardingRule 中引用的数据源名必须在 `dataSources` 中存在
- **DataNode**：每个 TableRule 的 actualDataNodes 不能为空；数据源名必须合法
- **分片策略**：StandardShardingStrategy 的 shardingColumn 不能为空；算法实例化成功
- **主键生成器**：column 不能为空；KeyGenerator 类型可识别
- **行表达式**：展开后 DataNode 数量 > 0

**校验通过后**，ShardingRule 对象不可变（immutable，所有字段 final），运行时不再校验。

### 对后续 ticket 的影响

- **#010 扩展机制** → 配置中的 `preciseAlgorithm: com.example.MyModShardingAlgorithm` 和 `type: SNOWFLAKE` 的实例化方式由 #010 决定。本 ticket 定义了配置中的表达形式（类名或类型名 + props），#010 决定如何从这些配置创建实例。
- **spec 章节组织（fog）** → 配置模型是 spec 的重要章节，现在结构已清晰。但章节组织是元决策，仍需等其他核心设计决策完成。
