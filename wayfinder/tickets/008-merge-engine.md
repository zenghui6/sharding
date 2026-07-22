---
id: "008"
title: "归并算法设计：ShardingResultSet 内的多分片结果合并"
type: grilling
status: resolved
claimed_by: agent
blocked_by: ["004", "007"]
labels: [wayfinder:grilling]
---

## Question

多个分片执行后的结果集如何归并成一个逻辑结果集返回给用户？

> **#001 已决策**：归并逻辑直接内联在 `ShardingResultSet` 内部，不抽取独立的 MergeEngine 组件。`ShardingResultSet.next()` 内部根据归并策略决定从哪个物理 ResultSet 取当前行。归并是惰性的——ShardingEngine 只负责创建 ShardingResultSet 并传入物理 ResultSet 列表，实际归并迭代在用户调 `next()` 时发生。

需要决策的设计问题：

1. **归并类型**（基础 DML/DQL + 分页场景）：
   - **流式归并（StreamMerge）**：将多个 ResultSet 的当前行做比较排序，每次取最小/最大的。适用于 ORDER BY + LIMIT。
   - **内存归并（MemoryMerge）**：将所有结果拉到内存中排序。适用于无 ORDER BY 或聚合。
   - **迭代归并**：简单的顺序遍历多个 ResultSet。
2. **分页归并**：LIMIT 场景下，每个分片取了 `offset + count` 条，归并后跳过 `offset` 条取 `count` 条。ShardingResultSet 如何实现这个 skip + limit？
3. **ORDER BY 归并**：如果 SQL 有 ORDER BY，需要多路归并排序。如何基于各分片已排序的结果做多路归并？
4. **无排序的归并**：没有 ORDER BY 时，直接顺序拼接各分片结果即可？
5. **归并策略选择**：ShardingResultSet 如何在构造时决定使用哪种归并策略？（基于 SQL AST 是否有 ORDER BY / LIMIT）

### 上下文

- 依赖路由引擎（#004）确定分片数量
- 依赖 SQL 改写引擎（#007）确定每个分片的 SQL 和分页参数
- 归并逻辑内联在 ShardingResultSet 中（#001 已决策）
- 基础 DML/DQL + 分页，无跨库 JOIN，无聚合（AVG 视 #007 决定）

---

## Resolution

### 1. 归并策略选择：基于 ORDER BY 选择

ShardingResultSet 构造时，根据 SQL AST 的特征决定归并策略：

| SQL 特征 | 归并策略 | 原因 |
|----------|---------|------|
| 有 ORDER BY | 流式归并（多路归并排序） | 各分片已排序（#007 保留 ORDER BY），做多路归并 |
| 无 ORDER BY | 迭代归并（顺序拼接） | 无需排序，直接拼接 |

分页（LIMIT）不是策略选择的依据，而是归并后的后处理（skip + take）。无论哪种策略，归并后都跳过 offset 条取 count 条。

**不纳入** 内存归并（MemoryMerge）——本次范围无聚合函数，无 ORDER BY 时直接迭代拼接即可，不需要全量加载到内存。

### 2. 流式归并（有 ORDER BY）：PriorityQueue 多路归并排序

每个分片的 ResultSet 已按 ORDER BY 排序。用一个 PriorityQueue（最小堆/最大堆）做多路归并：

```
1. 初始时，每个 ResultSet 调 next() 取第一行，放入 PriorityQueue
2. 堆顶元素是当前最小/最大行，弹出作为当前行返回给用户
3. 从被弹出的 ResultSet 再取下一行，放入堆
4. 重复直到堆空
```

```java
// ShardingResultSet 内部
PriorityQueue<ResultSetRow> queue;  // 按 ORDER BY 列比较

boolean mergeNext() {
    if (queue.isEmpty()) return false;
    currentRow = queue.poll();               // 弹出最小/最大行
    ResultSet rs = currentRow.source;
    if (rs.next()) {
        queue.offer(new ResultSetRow(rs, orderByColumns));  // 补充下一行
    }
    return true;
}
```

**关键点**：
- 比较器根据 ORDER BY 的列和方向（ASC/DESC）构建
- 内存只保持每个分片的当前行，不加载全量数据
- 惰性：用户调 next() 才推进归并

### 3. 迭代归并（无 ORDER BY）：顺序拼接

顺序遍历各分片 ResultSet，一个取完取下一个。无需排序，直接拼接。

```java
int currentRsIndex = 0;

boolean mergeNext() {
    while (currentRsIndex < resultSets.size()) {
        if (resultSets[currentRsIndex].next()) return true;
        currentRsIndex++;  // 当前分片取完，移到下一个
    }
    return false;
}
```

### 4. 分页归并：skip + take 计数器

无论流式归并还是迭代归并，归并后的结果如果带原始 LIMIT，需要跳过 offset 条取 count 条。在 ShardingResultSet 内部加一层计数器：

```java
int skippedCount = 0;   // 已跳过的行数
int returnedCount = 0;  // 已返回的行数
int offset;             // 原始 LIMIT 的 offset
int count;              // 原始 LIMIT 的 count

boolean next() {
    // 先跳过 offset 行
    while (skippedCount < offset) {
        if (!mergeNext()) return false;  // 归并层取下一行
        skippedCount++;
    }
    // 已跳过够，开始返回，最多 count 条
    if (returnedCount >= count) return false;
    boolean hasMore = mergeNext();
    if (hasMore) returnedCount++;
    return hasMore;
}
```

其中 `mergeNext()` 是流式归并或迭代归并的 next() 逻辑。无 LIMIT 时 offset=0, count=∞，skip+take 不生效。

### ShardingResultSet 整体结构

```java
class ShardingResultSet implements ResultSet {
    List<ResultSet> physicalResultSets;  // 各分片的物理 ResultSet
    MergeStrategy strategy;               // STREAM（有 ORDER BY）或 ITERATION（无）
    
    // 流式归并状态
    PriorityQueue<ResultSetRow> queue;
    
    // 迭代归并状态
    int currentRsIndex;
    
    // 分页状态
    int offset, count;
    int skippedCount, returnedCount;
    
    // 构造时根据 AST 特征选择策略
    ShardingResultSet(List<ResultSet> results, SQLStatement ast, int offset, int count) {
        this.physicalResultSets = results;
        this.offset = offset;
        this.count = count;
        this.strategy = hasOrderBy(ast) ? STREAM : ITERATION;
        // 初始化对应策略的状态
    }
    
    public boolean next() {
        // skip + take 逻辑包裹 mergeNext()
    }
    
    private boolean mergeNext() {
        return strategy == STREAM ? streamNext() : iterationNext();
    }
}
```

### 对后续 ticket 的影响

- #008 是流水线的最后一步，没有下游 ticket 被它阻塞。
- **spec 章节组织（fog）** → 核心流水线 6 步全部决策完成（只剩 #009 执行引擎和 #010 扩展机制），spec 章节组织迷雾接近锐化。
