package com.sharding.engine.routing;

import com.alibaba.druid.sql.SQLUtils;
import com.alibaba.druid.sql.ast.SQLStatement;
import com.alibaba.druid.sql.ast.statement.SQLDeleteStatement;
import com.alibaba.druid.sql.ast.statement.SQLExprTableSource;
import com.alibaba.druid.sql.ast.statement.SQLInsertStatement;
import com.alibaba.druid.sql.ast.statement.SQLSelectStatement;
import com.alibaba.druid.sql.ast.statement.SQLUpdateStatement;
import com.alibaba.druid.sql.dialect.mysql.ast.statement.MySqlInsertStatement;
import com.alibaba.druid.sql.dialect.mysql.ast.statement.MySqlSelectQueryBlock;
import com.sharding.config.DataNode;
import com.sharding.config.ShardingRule;
import com.sharding.config.TableRule;
import com.sharding.engine.routing.ConditionExtractor.Condition;
import com.sharding.exception.ShardingException;
import com.sharding.hint.HintManager;
import com.sharding.spi.ShardingValue;
import com.sharding.strategy.HintShardingStrategy;
import com.sharding.strategy.ShardingStrategy;
import com.sharding.strategy.StandardShardingStrategy;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 路由引擎 — 解析 SQL → 提取分片键条件 → 调用策略 → 生成路由单元
 *
 * <p>核心流程：
 * <ol>
 *   <li>用 Druid 解析 SQL 为 AST</li>
 *   <li>提取逻辑表名</li>
 *   <li>从 WHERE 子句提取分片键条件（= / IN / BETWEEN / > / <）</li>
 *   <li>调用对应的分片策略计算目标分片</li>
 *   <li>将目标表名映射到物理 DataNode，按数据源分组生成 RouteUnit</li>
 * </ol>
 * 无分片键条件时广播到所有节点。</p>
 *
 * @author spec
 * @since 2026-07-21
 */
public final class RoutingEngine {

    private final ShardingRule shardingRule;

    public RoutingEngine(ShardingRule shardingRule) {
        this.shardingRule = shardingRule;
    }

    /**
     * 执行路由
     *
     * @param sql 原始 SQL
     * @return 路由结果（含逻辑表名、路由类型、路由单元列表）
     */
    public RoutingResult route(String sql) {
        List<SQLStatement> statements = SQLUtils.parseStatements(sql, "mysql");
        if (statements.isEmpty()) {
            throw new ShardingException("无法解析 SQL: " + sql);
        }
        SQLStatement stmt = statements.get(0);
        return route(stmt, sql);
    }

    /**
     * 对已解析的 SQLStatement 执行路由
     *
     * @param stmt 已解析的 Druid SQLStatement
     * @param originalSql 原始 SQL（用于错误信息）
     * @return 路由结果
     */
    public RoutingResult route(SQLStatement stmt, String originalSql) {
        // 提取逻辑表名
        String logicTable = extractTableName(stmt);
        if (logicTable == null) {
            throw new ShardingException("无法从 SQL 中提取表名: " + originalSql);
        }

        TableRule tableRule = shardingRule.getTableRule(logicTable);
        if (tableRule == null) {
            throw new ShardingException("未找到表 [" + logicTable + "] 的分片规则");
        }

        // 提取 WHERE 条件（SELECT/UPDATE/DELETE）或 INSERT VALUES 条件
        Map<String, List<Condition>> conditions;
        if (stmt instanceof MySqlInsertStatement) {
            conditions = extractInsertConditions((MySqlInsertStatement) stmt, tableRule);
        } else {
            com.alibaba.druid.sql.ast.SQLExpr where = extractWhere(stmt);
            conditions = ConditionExtractor.extract(where);
        }

        // 执行路由
        RouteType routeType;
        List<DataNode> targetNodes;
        ShardingStrategy tableStrategy = tableRule.getTableStrategy();

        if (tableStrategy instanceof HintShardingStrategy) {
            // Hint 路由
            targetNodes = routeByHint(logicTable, (HintShardingStrategy) tableStrategy,
                    tableRule.getActualDataNodes());
            routeType = RouteType.PRECISE;
        } else if (hasShardingCondition(tableStrategy, conditions)) {
            // 精确/范围路由
            targetNodes = routeByConditions(logicTable, tableStrategy,
                    tableRule.getActualDataNodes(), conditions);
            routeType = RouteType.PRECISE;
        } else {
            // 广播路由
            targetNodes = tableRule.getActualDataNodes();
            routeType = RouteType.BROADCAST;
        }

        // 按数据源分组生成路由单元
        SQLRouteResult result = new SQLRouteResult(routeType, logicTable);
        Map<String, Set<String>> dsToTables = groupByDataSource(targetNodes);
        for (Map.Entry<String, Set<String>> entry : dsToTables.entrySet()) {
            result.addRouteUnit(new RouteUnit(entry.getKey(), entry.getValue()));
        }

        return new RoutingResult(result, stmt);
    }

    /**
     * 路由结果包装类 — 包含 SQLRouteResult 和原始 AST
     */
    public static final class RoutingResult {
        private final SQLRouteResult routeResult;
        private final SQLStatement sqlStatement;

        public RoutingResult(SQLRouteResult routeResult, SQLStatement sqlStatement) {
            this.routeResult = routeResult;
            this.sqlStatement = sqlStatement;
        }

        public SQLRouteResult getRouteResult() {
            return routeResult;
        }

        public SQLStatement getSqlStatement() {
            return sqlStatement;
        }
    }

    /**
     * 从 INSERT VALUES 中提取分片键条件
     *
     * <p>INSERT 没有 WHERE 子句，需要从 VALUES 中提取分片键值。
     * 找到分片键列在 INSERT 列表中的位置，取对应值构造 EQ 条件。</p>
     *
     * @param insertStmt INSERT 语句
     * @param tableRule  表规则
     * @return 列名 → 条件列表
     */
    private Map<String, List<Condition>> extractInsertConditions(
            MySqlInsertStatement insertStmt, TableRule tableRule) {
        Map<String, List<Condition>> conditions = new HashMap<>();

        ShardingStrategy strategy = tableRule.getTableStrategy();
        if (strategy == null || strategy.getShardingColumn() == null) {
            return conditions;
        }

        String shardingColumn = strategy.getShardingColumn().toLowerCase();

        // 找到分片键在 INSERT 列表中的位置
        List<com.alibaba.druid.sql.ast.SQLExpr> columns = insertStmt.getColumns();
        if (columns == null || columns.isEmpty()) {
            return conditions;
        }

        int shardingColumnIndex = -1;
        for (int i = 0; i < columns.size(); i++) {
            String colName = ConditionExtractor.extractColumnName(columns.get(i));
            if (shardingColumn.equalsIgnoreCase(colName)) {
                shardingColumnIndex = i;
                break;
            }
        }

        if (shardingColumnIndex == -1) {
            // INSERT 未包含分片键
            return conditions;
        }

        // 从 VALUES 中提取分片键值
        if (insertStmt.getValues() != null) {
            List<com.alibaba.druid.sql.ast.SQLExpr> values = insertStmt.getValues().getValues();
            if (shardingColumnIndex < values.size()) {
                Object value = ConditionExtractor.extractValue(values.get(shardingColumnIndex));
                if (value != null) {
                    conditions.computeIfAbsent(shardingColumn, k -> new ArrayList<>())
                            .add(Condition.comparison(shardingColumn,
                                    ConditionExtractor.Operator.EQ, value));
                }
            }
        }

        return conditions;
    }

    /**
     * 从 SQL 语句中提取逻辑表名
     */
    private String extractTableName(SQLStatement stmt) {
        if (stmt instanceof SQLSelectStatement) {
            MySqlSelectQueryBlock queryBlock = (MySqlSelectQueryBlock)
                    ((SQLSelectStatement) stmt).getSelect().getQuery();
            if (queryBlock.getFrom() instanceof SQLExprTableSource) {
                SQLExprTableSource tableSource = (SQLExprTableSource) queryBlock.getFrom();
                return tableSource.getTableName();
            }
        } else if (stmt instanceof MySqlInsertStatement) {
            return ((MySqlInsertStatement) stmt).getTableName().getSimpleName();
        } else if (stmt instanceof SQLUpdateStatement) {
            SQLUpdateStatement update = (SQLUpdateStatement) stmt;
            if (update.getTableSource() instanceof SQLExprTableSource) {
                return ((SQLExprTableSource) update.getTableSource()).getTableName();
            }
        } else if (stmt instanceof SQLDeleteStatement) {
            SQLDeleteStatement delete = (SQLDeleteStatement) stmt;
            if (delete.getTableSource() instanceof SQLExprTableSource) {
                return ((SQLExprTableSource) delete.getTableSource()).getTableName();
            }
        }
        return null;
    }

    /**
     * 从 SQL 语句中提取 WHERE 子句
     */
    private com.alibaba.druid.sql.ast.SQLExpr extractWhere(SQLStatement stmt) {
        if (stmt instanceof SQLSelectStatement) {
            MySqlSelectQueryBlock queryBlock = (MySqlSelectQueryBlock)
                    ((SQLSelectStatement) stmt).getSelect().getQuery();
            return queryBlock.getWhere();
        } else if (stmt instanceof MySqlInsertStatement) {
            // INSERT 没有 WHERE
            return null;
        } else if (stmt instanceof SQLUpdateStatement) {
            return ((SQLUpdateStatement) stmt).getWhere();
        } else if (stmt instanceof SQLDeleteStatement) {
            return ((SQLDeleteStatement) stmt).getWhere();
        }
        return null;
    }

    /**
     * 检查是否有分片键条件
     */
    private boolean hasShardingCondition(ShardingStrategy strategy,
                                          Map<String, List<Condition>> conditions) {
        if (strategy == null) {
            return false;
        }
        String shardingColumn = strategy.getShardingColumn();
        return shardingColumn != null && conditions.containsKey(shardingColumn.toLowerCase());
    }

    /**
     * 根据条件执行路由
     */
    @SuppressWarnings("unchecked")
    private List<DataNode> routeByConditions(String logicTable,
                                              ShardingStrategy strategy,
                                              List<DataNode> availableTargets,
                                              Map<String, List<Condition>> conditions) {
        String shardingColumn = strategy.getShardingColumn().toLowerCase();
        List<Condition> columnConditions = conditions.get(shardingColumn);

        // 优先处理精确条件（= / IN），没有则处理范围条件
        Condition preciseCond = null;
        Condition rangeCond = null;
        for (Condition cond : columnConditions) {
            if (cond.isPrecise()) {
                preciseCond = cond;
            } else if (cond.isRange()) {
                rangeCond = cond;
            }
        }

        Collection<String> targetTableNames;
        if (preciseCond != null) {
            if (preciseCond.getOperator() == ConditionExtractor.Operator.EQ) {
                ShardingValue.Precise<Comparable<?>> sv =
                        ShardingValue.Precise.of(shardingColumn,
                                (Comparable<?>) preciseCond.getValue());
                targetTableNames = strategy.doSharding(availableTargets, sv);
            } else {
                // IN
                Collection<Comparable<?>> values = new ArrayList<>();
                for (Object v : preciseCond.getValues()) {
                    values.add((Comparable<?>) v);
                }
                ShardingValue.Precise<Comparable<?>> sv =
                        ShardingValue.Precise.of(shardingColumn, values);
                targetTableNames = strategy.doSharding(availableTargets, sv);
            }
        } else if (rangeCond != null) {
            ShardingValue.Range<Comparable<?>> rv =
                    new ShardingValue.Range<>(shardingColumn,
                            (Comparable<?>) rangeCond.getLower(),
                            (Comparable<?>) rangeCond.getUpper());
            targetTableNames = strategy.doSharding(availableTargets, rv);
        } else {
            // 不应该到这里
            targetTableNames = Collections.emptySet();
        }

        // 映射表名到 DataNode
        return mapTableNamesToDataNodes(availableTargets, targetTableNames);
    }

    /**
     * Hint 路由
     */
    private List<DataNode> routeByHint(String logicTable,
                                        HintShardingStrategy strategy,
                                        List<DataNode> availableTargets) {
        HintManager hintManager = HintManager.get();
        if (hintManager == null) {
            // 无 Hint 值，广播
            return availableTargets;
        }
        Collection<Comparable<?>> hintValues = hintManager.getHintValues(logicTable);
        if (hintValues.isEmpty()) {
            return availableTargets;
        }
        ShardingValue.Hint hintValue = new ShardingValue.Hint(logicTable, hintValues);
        Collection<String> targetTableNames = strategy.doSharding(availableTargets, hintValue);
        return mapTableNamesToDataNodes(availableTargets, targetTableNames);
    }

    /**
     * 将目标表名集合映射到对应的 DataNode
     */
    private List<DataNode> mapTableNamesToDataNodes(List<DataNode> availableTargets,
                                                      Collection<String> targetTableNames) {
        List<DataNode> result = new ArrayList<>();
        for (DataNode node : availableTargets) {
            if (targetTableNames.contains(node.getTableName())) {
                result.add(node);
            }
        }
        return result;
    }

    /**
     * 按数据源分组
     */
    private Map<String, Set<String>> groupByDataSource(List<DataNode> nodes) {
        Map<String, Set<String>> result = new LinkedHashMap<>();
        for (DataNode node : nodes) {
            result.computeIfAbsent(node.getDataSourceName(), k -> new LinkedHashSet<>())
                    .add(node.getTableName());
        }
        return result;
    }
}
