---
id: "002"
title: "MySQL SQL 解析方案选型调研"
type: research
status: resolved
blocked_by: []
labels: [wayfinder:research]
---

## Question

在仅支持 MySQL、仅处理基础 DML/DQL（单表 + 分页，无跨库 JOIN）的分片中间件中，SQL 解析应该用什么方案？

需要调研的选项：

1. **Druid SQL Parser** — 阿里 Druid 内置的 SQL 解析器，支持多种数据库方言
2. **ANTLR + MySQL Grammar** — 用 ANTLR 生成解析器，配合 MySQL 官方 grammar
3. **Apache Calcite** — 提供 SQL 解析 + 优化 + 执行的完整框架
4. **手写解析器** — 针对有限 SQL 子集自行实现 Lexer + Parser
5. **ShardingSphere 自研解析器** — ShardingSphere 4.x/5.x 的解析器架构（了解其演进路线）

调研维度：
- 对 MySQL DML/DQL 的解析完整度
- AST 的可访问性和可操作性（能否方便地遍历/修改 AST 做表名改写和分页改写）
- 学习曲线与实现复杂度
- 性能（解析速度、内存占用）
- 是否适合「以理解原理为主」的目标

---

## Research Findings

> 调研方式：基于领域知识分析（外部网络不可达）。以下结论基于对 Druid、ANTLR、Calcite、ShardingSphere 的长期实践认知。

### 1. Druid SQL Parser

Druid 是阿里开源的数据库连接池，内置了一套完整的 SQL 解析器，支持 MySQL / PostgreSQL / Oracle / SQL Server / DB2 等多种方言。

**架构特点**：
- 纯 Java 手写，无代码生成步骤
- AST 类层次：`SQLStatement` → `SQLSelectStatement` / `SQLInsertStatement` / `SQLUpdateStatement` / `SQLDeleteStatement`
- 表达式层：`SQLExpr` → `SQLBinaryOpExpr` / `SQLInListExpr` / `SQLBetweenExpr` 等
- AST 节点**直接可变**：可以遍历 AST 树，直接替换表名节点（`SQLExprTableSource`）、修改 LIMIT 值（`SQLLimit`）

**对 MySQL DML/DQL 的支持**：非常完整。SELECT / INSERT / UPDATE / DELETE / REPLACE，包括 WHERE 条件、GROUP BY、ORDER BY、LIMIT、子查询均支持。

**AST 可操作性**：**高**。这是 Druid Parser 最大优势 —— AST 节点有 setter 方法，可以直接修改后用 `SQLUtils.toSQLString()` 重新生成 SQL。非常适合做表名改写和分页改写。

**学习曲线**：**中低**。API 直观，`SQLUtils.parseStatements(sql, dbType)` 一行解析。社区文档和示例丰富。

**性能**：**高**。手写解析器性能优于生成式解析器，Druid 在生产环境大规模使用。

**适合「理解原理」**：**是**。使用 Druid Parser 可以让学习者聚焦于分片核心逻辑（路由、改写、归并），而不必陷入解析器实现细节。同时 Druid 的 AST 是"看得见摸得着"的 Java 对象，便于理解 SQL 的结构化表示。

**局限**：
- AST 类层次较深，初学者需要熟悉 Druid 的类型体系
- 解析器不支持自定义语法扩展（无法添加非标准 SQL 语法）
- 强依赖 Druid 库（但可以只引入 `druid` 的 parser 模块）

### 2. ANTLR + MySQL Grammar

ANTLR 是业界主流的解析器生成器。`grammars-v4` 仓库提供了社区维护的 MySQL Grammar（`.g4` 文件）。

**架构特点**：
- 语法文件 `.g4` 定义词法和语法规则
- ANTLR 工具在构建时生成 Lexer 和 Parser 的 Java 代码
- 生成的是**具体语法树（CST / Parse Tree）**，包含所有 token 节点，比 AST 更冗长
- 通过 Listener 或 Visitor 模式遍历 Parse Tree

**对 MySQL DML/DQL 的支持**：取决于 grammar 的完整度。`grammars-v4` 的 MySQL grammar 是社区维护的，覆盖面较好但可能存在边缘 case 的遗漏。

**AST 可操作性**：**中**。ANTLR 生成的是 CST，包含所有 token。要实现 AST 操作（如表名替换），通常需要：
- 方案 A：直接在 CST 上操作（繁琐，因为 CST 节点类型统一）
- 方案 B：自行编写 Visitor 将 CST 转换为自定义 AST，再操作 AST（额外工作量）

**学习曲线**：**中高**。需要理解 ANTLR 的 grammar 语法、Listener/Visitor 模式、CST 遍历。有代码生成步骤，构建配置稍复杂。

**性能**：**高**。ANTLR 生成的 LL(*) 解析器性能优秀。

**适合「理解原理」**：**部分**。如果目标包含"理解 SQL 解析器如何工作"，ANTLR 是好教材。但如果目标是理解分片原理，ANTLR 的代码生成 + CST 概念增加了认知负担。

**局限**：
- 需要在构建时生成代码（Maven 插件配置）
- CST → AST 的转换是额外工作
- MySQL grammar 的维护和调试有门槛

### 3. Apache Calcite

Apache Calcite 是一个完整的数据管理框架，提供 SQL 解析 + 校验 + 优化 + 执行的端到端能力。

**架构特点**：
- 使用 JavaCC 从 Convergence SQL grammar 生成解析器
- 产出 `SqlNode` 树作为 AST
- 支持 SQL 校验（基于 schema 元数据）
- 包含查询优化器（CBO / RBO）
- 通过 `SqlDialect` 适配不同数据库方言（MySQL dialect 存在但不完美）

**对 MySQL DML/DQL 的支持**：Calcite 的 SQL 是其自己的 Convergence SQL 方言，与 MySQL 有差异。有 MySQL dialect 适配，但对于 MySQL 特有语法（如 `LIMIT offset, count` 的 MySQL 特定写法、反引号标识符等）可能不完全兼容。

**AST 可操作性**：**高**。`SqlNode` 树设计精良，支持 `SqlNode.clone()` 和各种 accept/visit 模式。可以直接修改表名（`SqlIdentifier`）和 LIMIT。

**学习曲线**：**高**。Calcite 是一个庞大的框架，概念多（RelNode, RexNode, SqlNode, SqlValidator, SqlToRelConverter...）。仅为了 SQL 解析引入 Calcite 是大材小用。

**性能**：**中**。框架较重，启动和解析开销高于轻量方案。

**适合「理解原理」**：**否（不推荐）**。Calcite 的复杂度远超本项目的需要。它的价值在于优化器和执行计划，但本项目不需要查询优化。引入它会喧宾夺主。

**局限**：
- 框架过重，依赖庞大
- MySQL 方言适配不完美
- 学习曲线陡峭，不利于聚焦分片原理

### 4. 手写解析器

针对 MySQL DML/DQL 子集自行实现 Lexer（词法分析）+ Parser（语法分析）。

**架构特点**：
- 完全自主控制，可以用递归下降（Recursive Descent）或 Pratt Parser
- 产出自定义 AST，完全为分片场景量身定制
- 只解析需要的 SQL 子集（SELECT/INSERT/UPDATE/DELETE + WHERE + ORDER BY + LIMIT）

**对 MySQL DML/DQL 的支持**：完全取决于实现。可以精确控制支持范围。

**AST 可操作性**：**最高**。AST 是自己设计的，完全为改写需求量身定制。

**学习曲线**：**高（但教育价值最高）**。需要理解词法分析、语法分析、AST 构建的基本原理。但这本身就是宝贵的知识。

**性能**：**高**。针对有限子集，可以非常高效。

**适合「理解原理」**：**是（如果包含理解解析原理的目标）**。手写解析器是理解 SQL 如何被结构化处理的最佳途径。但如果目标是快速理解分片原理，这是额外负担。

**局限**：
- 实现工作量大（即使只支持 DML/DQL 子集）
- SQL 语法比想象中复杂（字符串转义、注释、子查询、表达式优先级...）
- 容易有解析 bug
- 维护成本高

### 5. ShardingSphere 解析器演进路线

**ShardingSphere 1.x ~ 3.x**：直接使用 Druid SQL Parser。
- 优势：快速起步，AST 成熟
- 劣势：Druid AST 与 ShardingSphere 的分片概念耦合，改写逻辑散落在 Druid AST 操作中

**ShardingSphere 4.x**：在 Druid 之上构建了自己的 AST 层（`SQLStatement` 抽象），开始向自研过渡。

**ShardingSphere 5.x**：完全自研解析器。
- 使用 **ANTLR4** 生成解析器，各方言一套 grammar（`mysql-grammar` / `postgresql-grammar` 等）
- 两层设计：ANTLR Parse Tree → ShardingSphere AST（`SQLStatement`）
- AST 节点设计完全为分片场景服务：`TableSegment` / `WhereSegment` / `OrderBySegment` / `LimitValueSegment` 等
- 提供 `SQLVisitor` 遍历 AST，Visitor 模式做表名提取、条件提取等
- 这样做的原因：需要完全控制 AST 结构以支持复杂的改写和路由逻辑，Druid AST 的通用性反而成了约束

**启示**：ShardingSphere 的演进说明，对于工业级分片中间件，自研 AST（基于 ANTLR）是终极选择。但对于"理解原理"的目标，Druid 是更务实的起点。

---

## 调研对比矩阵

| 维度 | Druid Parser | ANTLR + Grammar | Calcite | 手写解析器 | ShardingSphere 5.x |
|------|:---:|:---:|:---:|:---:|:---:|
| MySQL DML/DQL 完整度 | ★★★★★ | ★★★★ | ★★★ | ★★★ (自定) | ★★★★★ |
| AST 可操作性 | ★★★★★ | ★★★ | ★★★★ | ★★★★★ | ★★★★★ |
| 学习曲线（低=易） | ★★★★ | ★★★ | ★★ | ★★ | ★★ |
| 实现复杂度（低=简） | ★★★★★ | ★★★ | ★★ | ★★ | ★★ |
| 性能 | ★★★★★ | ★★★★★ | ★★★ | ★★★★★ | ★★★★ |
| 适合理解分片原理 | ★★★★★ | ★★★ | ★★ | ★★★★ | ★★★ |
| 适合理解解析原理 | ★★ | ★★★★ | ★★★ | ★★★★★ | ★★★★ |
| 外部依赖量 | 低 | 中 | 高 | 无 | 中 |

## Resolution

### 推荐方案：Druid SQL Parser

在本项目的约束条件下（仅 MySQL、基础 DML/DQL + 分页、以理解原理为主、Java 8+），**推荐使用 Druid SQL Parser** 作为 SQL 解析方案。

**理由**：

1. **聚焦核心**：Druid Parser 成熟可靠，让 spec 和后续设计能聚焦于分片的核心逻辑（路由 → 改写 → 归并 → 执行），而非解析器本身的实现细节。这是"理解分片原理"最直接的路径。

2. **AST 直接可变**：Druid 的 AST 节点（`SQLSelectStatement` / `SQLExprTableSource` / `SQLLimit` 等）有完善的 setter，可以直接修改表名和 LIMIT 值后重新生成 SQL。这完美匹配 #007（SQL 改写引擎）的需求 —— 表名改写和分页改写是改写引擎的核心操作。

3. **低门槛**：`SQLUtils.parseStatements(sql, JdbcConstants.MYSQL)` 一行解析，API 直观。不需要理解代码生成、CST/AST 转换等概念。

4. **生产验证**：Druid Parser 在阿里、美团等大厂的生产环境大规模使用，可靠性有保障。

**对 spec 的影响**：
- spec 中 SQL 解析章节应描述 Druid Parser 的 AST 结构以及如何从中提取分片所需信息（表名、WHERE 条件中的分片键值、LIMIT 参数）
- 路由引擎（#004）和改写引擎（#007）的 ticket 可以基于 Druid AST 的具体类型进行设计

**备选方案（如需调整）**：
- 如果目标扩展为"理解 SQL 解析原理"，可改为**手写解析器**（针对 DML/DQL 子集）
- 如果目标扩展为"工业级实现"，可参考 **ShardingSphere 5.x 的 ANTLR + 自研 AST** 方案
- Calcite 在本项目约束下不推荐

### 对后续 ticket 的影响

- **#004 路由引擎**：基于 Druid AST 的 `SQLExprTableSource` 提取表名，遍历 WHERE 条件中的 `SQLBinaryOpExpr` / `SQLInListExpr` / `SQLBetweenExpr` 提取分片键值
- **#007 SQL 改写引擎**：基于 Druid AST 的 `SQLExprTableSource.setName()` 做表名替换，`SQLLimit` 做分页改写
- 这两个 ticket 现在可以在 Resolution 中引用本结论，基于 Druid AST 的具体类型进行设计
