package com.sharding.engine.rewrite;

import com.alibaba.druid.sql.SQLUtils;
import com.alibaba.druid.sql.ast.SQLLimit;
import com.alibaba.druid.sql.ast.SQLStatement;
import com.alibaba.druid.sql.ast.statement.SQLDeleteStatement;
import com.alibaba.druid.sql.ast.statement.SQLExprTableSource;
import com.alibaba.druid.sql.ast.statement.SQLSelectStatement;
import com.alibaba.druid.sql.ast.statement.SQLUpdateStatement;
import com.alibaba.druid.sql.dialect.mysql.ast.statement.MySqlInsertStatement;
import com.alibaba.druid.sql.dialect.mysql.ast.statement.MySqlSelectQueryBlock;
import com.sharding.engine.routing.RouteUnit;
import com.sharding.engine.routing.RoutingEngine.RoutingResult;
import com.sharding.engine.routing.SQLRouteResult;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * SQL 改写引擎 — 逻辑 SQL → 物理执行单元
 *
 * <p>两类改写：
 * <ol>
 *   <li>表名改写：将逻辑表名替换为物理表名</li>
 *   <li>分页改写：将 LIMIT offset, count 改写为 LIMIT 0, offset+count
 *       （确保每个分片返回足够多的行用于归并）</li>
 * </ol>
 * 每个 RouteUnit 的每张物理表生成一条 PhysicalSQL。</p>
 *
 * @author spec
 * @since 2026-07-21
 */
public final class SQLRewriteEngine {

    /**
     * 对路由结果执行 SQL 改写
     *
     * @param routingResult 路由结果（含原始 AST 和路由单元）
     * @return 物理执行单元列表
     */
    public List<PhysicalSQL> rewrite(RoutingResult routingResult) {
        SQLStatement stmt = routingResult.getSqlStatement();
        SQLRouteResult routeResult = routingResult.getRouteResult();
        String logicTable = routeResult.getLogicTable();

        List<PhysicalSQL> result = new ArrayList<>();

        for (RouteUnit routeUnit : routeResult.getRouteUnits()) {
            for (String physicalTable : routeUnit.getTableNames()) {
                // 克隆 AST 避免污染原始解析结果
                SQLStatement cloned = cloneStatement(stmt);

                // 1. 表名改写
                rewriteTableName(cloned, logicTable, physicalTable);

                // 2. 分页改写（仅 SELECT）
                if (cloned instanceof SQLSelectStatement) {
                    rewritePagination((SQLSelectStatement) cloned);
                }

                // 3. 生成 SQL 字符串
                String sql = SQLUtils.toSQLString(cloned, "mysql").trim();
                result.add(new PhysicalSQL(routeUnit.getDataSourceName(), sql, physicalTable));
            }
        }

        return result;
    }

    /**
     * 克隆 SQL 语句（深拷贝）
     */
    private SQLStatement cloneStatement(SQLStatement stmt) {
        // Druid 的 SQLStatement 实现了 Cloneable
        return (SQLStatement) stmt.clone();
    }

    /**
     * 表名改写 — 将 AST 中所有引用逻辑表名的地方替换为物理表名
     *
     * @param stmt          SQL 语句 AST
     * @param logicTable    逻辑表名
     * @param physicalTable 物理表名
     */
    private void rewriteTableName(SQLStatement stmt, String logicTable, String physicalTable) {
        if (stmt instanceof SQLSelectStatement) {
            MySqlSelectQueryBlock queryBlock = (MySqlSelectQueryBlock)
                    ((SQLSelectStatement) stmt).getSelect().getQuery();
            if (queryBlock.getFrom() instanceof SQLExprTableSource) {
                SQLExprTableSource tableSource = (SQLExprTableSource) queryBlock.getFrom();
                if (logicTable.equalsIgnoreCase(tableSource.getTableName())) {
                    tableSource.setExpr(new com.alibaba.druid.sql.ast.expr.SQLIdentifierExpr(physicalTable));
                }
            }
        } else if (stmt instanceof MySqlInsertStatement) {
            MySqlInsertStatement insert = (MySqlInsertStatement) stmt;
            if (logicTable.equalsIgnoreCase(insert.getTableName().getSimpleName())) {
                insert.setTableName(new com.alibaba.druid.sql.ast.expr.SQLIdentifierExpr(physicalTable));
            }
        } else if (stmt instanceof SQLUpdateStatement) {
            SQLUpdateStatement update = (SQLUpdateStatement) stmt;
            if (update.getTableSource() instanceof SQLExprTableSource) {
                SQLExprTableSource tableSource = (SQLExprTableSource) update.getTableSource();
                if (logicTable.equalsIgnoreCase(tableSource.getTableName())) {
                    tableSource.setExpr(new com.alibaba.druid.sql.ast.expr.SQLIdentifierExpr(physicalTable));
                }
            }
        } else if (stmt instanceof SQLDeleteStatement) {
            SQLDeleteStatement delete = (SQLDeleteStatement) stmt;
            if (delete.getTableSource() instanceof SQLExprTableSource) {
                SQLExprTableSource tableSource = (SQLExprTableSource) delete.getTableSource();
                if (logicTable.equalsIgnoreCase(tableSource.getTableName())) {
                    tableSource.setExpr(new com.alibaba.druid.sql.ast.expr.SQLIdentifierExpr(physicalTable));
                }
            }
        }
    }

    /**
     * 分页改写 — LIMIT offset, count → LIMIT 0, offset+count
     *
     * <p>分片场景下，每个分片返回的行需要足够多，
     * 以便归并引擎完成 offset 跳过和 count 截取。
     * 因此将每个分片的 LIMIT 改为从头取 offset+count 行。</p>
     *
     * @param selectStmt SELECT 语句
     */
    private void rewritePagination(SQLSelectStatement selectStmt) {
        MySqlSelectQueryBlock queryBlock = (MySqlSelectQueryBlock)
                selectStmt.getSelect().getQuery();
        SQLLimit limit = queryBlock.getLimit();
        if (limit == null) {
            return;
        }

        // 获取原始 offset 和 row count
        com.alibaba.druid.sql.ast.SQLExpr offsetExpr = limit.getOffset();
        com.alibaba.druid.sql.ast.SQLExpr rowCountExpr = limit.getRowCount();

        long offset = 0;
        long rowCount = 0;

        if (offsetExpr != null) {
            offset = parseLong(offsetExpr);
        }
        if (rowCountExpr != null) {
            rowCount = parseLong(rowCountExpr);
        }

        if (offset <= 0) {
            // 无 offset，无需改写
            return;
        }

        // 改写: LIMIT 0, offset + count
        long newRowCount = offset + rowCount;
        limit.setOffset(new com.alibaba.druid.sql.ast.expr.SQLIntegerExpr(0));
        limit.setRowCount(new com.alibaba.druid.sql.ast.expr.SQLIntegerExpr(newRowCount));
    }

    /**
     * 从 SQLExpr 解析 long 值
     */
    private long parseLong(com.alibaba.druid.sql.ast.SQLExpr expr) {
        if (expr instanceof com.alibaba.druid.sql.ast.expr.SQLIntegerExpr) {
            return ((com.alibaba.druid.sql.ast.expr.SQLIntegerExpr) expr).getNumber().longValue();
        }
        if (expr instanceof com.alibaba.druid.sql.ast.expr.SQLValuableExpr) {
            Object val = ((com.alibaba.druid.sql.ast.expr.SQLValuableExpr) expr).getValue();
            if (val instanceof Number) {
                return ((Number) val).longValue();
            }
        }
        return 0;
    }
}
