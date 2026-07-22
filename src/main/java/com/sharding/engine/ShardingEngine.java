package com.sharding.engine;

import com.alibaba.druid.sql.SQLUtils;
import com.alibaba.druid.sql.ast.SQLStatement;
import com.alibaba.druid.sql.ast.expr.SQLIdentifierExpr;
import com.alibaba.druid.sql.ast.expr.SQLIntegerExpr;
import com.alibaba.druid.sql.ast.expr.SQLNullExpr;
import com.alibaba.druid.sql.ast.statement.SQLInsertStatement;
import com.alibaba.druid.sql.dialect.mysql.ast.statement.MySqlInsertStatement;
import com.sharding.config.ShardingRule;
import com.sharding.config.TableRule;
import com.sharding.engine.execute.ExecutionEngine;
import com.sharding.engine.merge.MergeContext;
import com.sharding.engine.merge.MergeContextExtractor;
import com.sharding.engine.merge.MergeEngine;
import com.sharding.engine.rewrite.PhysicalSQL;
import com.sharding.engine.rewrite.SQLRewriteEngine;
import com.sharding.engine.routing.RoutingEngine;
import com.sharding.spi.KeyGenerator;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Iterator;
import java.util.List;
/**
 * ShardingEngine — 分片引擎，编排完整流水线
 *
 * <p>核心流水线：parse → generateKey → route → rewrite → execute → merge
 * <ol>
 *   <li>parse: Druid 解析 SQL 为 AST</li>
 *   <li>generateKey: INSERT 场景下，用 Snowflake 生成全局主键</li>
 *   <li>route: 根据分片键条件路由到目标分片</li>
 *   <li>rewrite: 逻辑表名改写为物理表名，分页 LIMIT 改写</li>
 *   <li>execute: 串行执行物理 SQL，快速失败</li>
 *   <li>merge: 多路 ResultSet 归并（流式/迭代），分页 skip+take</li>
 * </ol>
 * 非线程安全，每次调用创建新的执行上下文。</p>
 *
 * @author spec
 * @since 2026-07-21
 */
public final class ShardingEngine {

    private final ShardingRule shardingRule;
    private final RoutingEngine routingEngine;
    private final SQLRewriteEngine rewriteEngine;
    private final ExecutionEngine executionEngine;

    public ShardingEngine(ShardingRule shardingRule) {
        this.shardingRule = shardingRule;
        this.routingEngine = new RoutingEngine(shardingRule);
        this.rewriteEngine = new SQLRewriteEngine();
        this.executionEngine = new ExecutionEngine(shardingRule.getDataSources());
    }

    /**
     * 执行查询 SQL（SELECT）
     *
     * @param sql 逻辑 SQL
     * @return 归并后的行迭代器
     * @throws SQLException 执行异常
     */
    public QueryResult executeQuery(String sql) throws SQLException {
        // 1. route
        RoutingEngine.RoutingResult routingResult = routingEngine.route(sql);
        SQLStatement stmt = routingResult.getSqlStatement();

        // 2. rewrite
        List<PhysicalSQL> physicalSQLs = rewriteEngine.rewrite(routingResult);

        // 3. execute
        List<ResultSet> resultSets = executionEngine.execute(physicalSQLs);

        // 4. extract column names from first ResultSet
        String[] columnNames = extractColumnNames(resultSets);

        // 5. extract merge context（使用原始 SQL 的 ORDER BY 和 LIMIT）
        MergeContext mergeContext = MergeContextExtractor.extract(stmt);

        // 6. merge
        MergeEngine mergeEngine = new MergeEngine(resultSets, mergeContext);
        Iterator<Object[]> rows = mergeEngine.merge();
        return new QueryResult(rows, columnNames);
    }

    /**
     * 从第一个 ResultSet 提取列名
     */
    private String[] extractColumnNames(List<ResultSet> resultSets) throws SQLException {
        if (resultSets.isEmpty()) {
            return new String[0];
        }
        ResultSet rs = resultSets.get(0);
        int count = rs.getMetaData().getColumnCount();
        String[] names = new String[count];
        for (int i = 1; i <= count; i++) {
            String label = rs.getMetaData().getColumnLabel(i);
            names[i - 1] = label != null ? label : rs.getMetaData().getColumnName(i);
        }
        return names;
    }

    /**
     * 执行更新 SQL（INSERT/UPDATE/DELETE）
     *
     * <p>INSERT 场景：如果配置了 KeyGenerator 且 INSERT 未包含主键列，
     * 先生成主键。生成在路由之前，因为主键可能就是分片键。</p>
     *
     * @param sql 逻辑 SQL
     * @return 受影响行数总和
     * @throws SQLException 执行异常
     */
    public int executeUpdate(String sql) throws SQLException {
        // 1. parse（预解析，检查是否是 INSERT）
        List<SQLStatement> statements = SQLUtils.parseStatements(sql, "mysql");
        SQLStatement stmt = statements.get(0);

        // 2. generateKey（仅 INSERT）
        if (stmt instanceof MySqlInsertStatement) {
            sql = tryGenerateKey((MySqlInsertStatement) stmt, sql);
            // 重新解析，因为 SQL 可能被修改
            statements = SQLUtils.parseStatements(sql, "mysql");
            stmt = statements.get(0);
        }

        // 3. route
        RoutingEngine.RoutingResult routingResult = routingEngine.route(stmt, sql);

        // 4. rewrite
        List<PhysicalSQL> physicalSQLs = rewriteEngine.rewrite(routingResult);

        // 5. execute
        return executionEngine.executeUpdate(physicalSQLs);
    }

    /**
     * 为 INSERT 语句生成分布式主键并注入 AST
     *
     * <p>两种场景：
     * <ol>
     *   <li>INSERT 未包含主键列：将主键列追加到列列表，为每行 VALUES 生成主键值</li>
     *   <li>INSERT 包含主键列但值为 NULL：替换为生成的主键值</li>
     * </ol>
     * 主键生成在路由之前执行——如果主键同时是分片键，
     * 必须在路由前生成，否则路由引擎拿不到分片键值。</p>
     *
     * @param insertStmt INSERT 语句 AST
     * @param originalSql 原始 SQL（未修改时原样返回）
     * @return 可能改写后的 SQL 文本
     */
    private String tryGenerateKey(MySqlInsertStatement insertStmt, String originalSql) {
        String tableName = insertStmt.getTableName().getSimpleName();
        TableRule tableRule = shardingRule.getTableRule(tableName);
        if (tableRule == null || tableRule.getKeyGenerator() == null) {
            return originalSql;
        }

        KeyGenerator keyGenerator = tableRule.getKeyGenerator();
        String keyColumn = tableRule.getKeyGeneratorColumn();

        // INSERT 必须有显式列列表才能安全注入主键
        List<com.alibaba.druid.sql.ast.SQLExpr> columns = insertStmt.getColumns();
        if (columns == null || columns.isEmpty()) {
            return originalSql;
        }

        // 检查 INSERT 是否已包含主键列
        int keyColumnIndex = -1;
        for (int i = 0; i < columns.size(); i++) {
            if (columns.get(i) instanceof SQLIdentifierExpr) {
                String colName = ((SQLIdentifierExpr) columns.get(i)).getName();
                if (keyColumn.equalsIgnoreCase(colName)) {
                    keyColumnIndex = i;
                    break;
                }
            }
        }

        if (keyColumnIndex == -1) {
            // 场景1：INSERT 未包含主键列 → 追加列 + 为每行生成主键
            columns.add(new SQLIdentifierExpr(keyColumn));
            for (SQLInsertStatement.ValuesClause values : insertStmt.getValuesList()) {
                Comparable<?> generatedKey = keyGenerator.generateKey();
                values.addValue(new SQLIntegerExpr((Long) generatedKey));
            }
        } else {
            // 场景2：INSERT 包含主键列 → 检查值是否为 NULL，是则替换
            for (SQLInsertStatement.ValuesClause values : insertStmt.getValuesList()) {
                List<com.alibaba.druid.sql.ast.SQLExpr> valueList = values.getValues();
                if (keyColumnIndex < valueList.size()) {
                    com.alibaba.druid.sql.ast.SQLExpr valueExpr = valueList.get(keyColumnIndex);
                    if (valueExpr instanceof SQLNullExpr) {
                        Comparable<?> generatedKey = keyGenerator.generateKey();
                        valueList.set(keyColumnIndex, new SQLIntegerExpr((Long) generatedKey));
                    }
                }
            }
        }

        // 从修改后的 AST 重新生成 SQL
        return SQLUtils.toSQLString(insertStmt, "mysql");
    }
}
