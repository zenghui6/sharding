---
id: "003"
title: "分片策略模型：分片键、算法、策略如何抽象"
type: grilling
status: resolved
claimed_by: agent
blocked_by: []
labels: [wayfinder:grilling]
---

## Question

如何抽象分片模型的核心概念？

需要决策的设计问题：

1. **分片键（ShardingKey）**：如何定义？是列名 + 值的组合，还是有更丰富的语义？
2. **分片算法（ShardingAlgorithm）**：
   - 精确分片（PreciseShardingAlgorithm，= / IN）
   - 范围分片（RangeShardingAlgorithm，BETWEEN / > / <）
   - 复合分片（ComplexKeysShardingAlgorithm，多分片键）
   - Hint 分片（强制路由）
   - 算法接口如何设计？
3. **分片策略（ShardingStrategy）**：如何将分片键和算法组合成策略？标准策略 vs 行表达式策略（inline）？
4. **DataNode 模型**：如何表达「逻辑表 → 物理库.物理表」的映射？如 `ds_${0..1}.t_order_${0..3}`
5. **binding table / broadcast table**：绑定表（JOIN 时同库路由）和广播表（全库广播）的概念是否纳入本次设计？（注意：跨库 JOIN 本身已 out of scope，但绑定表路由的概念可能影响路由引擎设计）

### 上下文

- 仅分库分表，无读写分离
- 基础 DML/DQL，单表 + 分页
- 参考实现 ShardingSphere 的分片模型

---

## Resolution

### 1. DataNode 模型：显式列表 + 行表达式语法糖

**核心模型**：
```java
class DataNode {
    String dataSourceName;  // 物理数据源名，如 "ds_0"
    String tableName;        // 物理表名，如 "t_order_0"
}
```

一个 `TableRule` 持有 `List<DataNode>`，表示逻辑表的所有物理节点。如 `t_order` → `[ds_0.t_order_0, ds_0.t_order_1, ds_1.t_order_0, ds_1.t_order_1]`。

**行表达式作为配置语法糖**：`ds_${0..1}.t_order_${0..3}` 在配置加载时展开为显式 DataNode 列表。内部模型统一用显式列表，行表达式只存在于配置层，不进入运行时。

### 2. 分片键：就是列名，是策略的配置字段

分片键就是列名（`String`），作为 `StandardShardingStrategy` 的配置字段。不需要单独的 ShardingKey 类——列名是策略的一部分，运行时由路由引擎从 SQL WHERE 中提取该列的值传给算法。

### 3. 分片算法：三种独立接口

纳入精确分片、范围分片、Hint 分片。**不纳入复合分片**（多分片键），模型保持简洁。

```java
// 精确分片：处理 = / IN
interface PreciseShardingAlgorithm {
    String doSharding(List<DataNode> targets, PreciseShardingValue value);
}
// PreciseShardingValue = 列名 + 单值(=) 或值集合(IN)

// 范围分片：处理 BETWEEN / > / <
interface RangeShardingAlgorithm {
    Collection<String> doSharding(List<DataNode> targets, RangeShardingValue value);
}
// RangeShardingValue = 列名 + 区间(lower, upper)

// Hint 分片：强制路由，值来自 HintManager
interface HintShardingAlgorithm {
    Collection<String> doSharding(List<DataNode> targets, HintShardingValue value);
}
// HintShardingValue = 列名 + Hint值（不从SQL提取）
```

一个算法类可同时实现多个接口（如同时支持精确和范围）。路由引擎根据 SQL 条件类型调用对应接口。

### 4. 分片策略：三种类型

```java
// 标准策略：分片键列名 + 精确算法（+ 可选范围算法）
class StandardShardingStrategy {
    String shardingColumn;              // 分片键列名
    PreciseShardingAlgorithm precise;   // = / IN 时调用
    RangeShardingAlgorithm range;       // BETWEEN / > / < 时调用（可选）
}
// 路由引擎从 SQL WHERE 提取该列的值，按条件类型调对应算法
// SQL 中无分片键条件时，广播到所有目标

// Hint 策略：不分片键列名，值来自 HintManager
class HintShardingStrategy {
    HintShardingAlgorithm hint;
}

// None 策略：不路由，广播到所有物理节点
class NoneShardingStrategy {}
```

### 5. 绑定表 / 广播表：都不纳入

绑定表（binding table）的主要价值是让跨表 JOIN 在单库内完成，但跨库 JOIN 已 out of scope。广播表（broadcast table）在单表查询场景用处不大。两者都不纳入，模型保持最简。

### 对后续 ticket 的影响

- **#004 路由引擎** → 已解除阻塞。路由引擎的输入是 SQL AST（Druid，见 #002）+ ShardingRule（含 TableRule + ShardingStrategy，本 ticket 定义），输出是 `List<DataNode>` 或 RouteUnit。路由引擎需要：从 AST 提取分片键值 → 按条件类型调对应算法 → 收集目标 DataNode。
- **#005 主键生成** → 已解除阻塞。
- **#006 配置模型** → 已解除阻塞。可以设计 ShardingRule / TableRule / DataNode / ShardingStrategy 的配置结构，行表达式的语法规则。
