package com.sharding.engine.merge;

import com.alibaba.druid.sql.ast.SQLExpr;
import com.alibaba.druid.sql.ast.SQLOrderBy;
import com.alibaba.druid.sql.ast.expr.SQLIntegerExpr;
import com.alibaba.druid.sql.ast.expr.SQLValuableExpr;
import com.alibaba.druid.sql.ast.statement.SQLSelectOrderByItem;
import com.alibaba.druid.sql.ast.statement.SQLSelectStatement;
import com.alibaba.druid.sql.dialect.mysql.ast.statement.MySqlSelectQueryBlock;

import java.util.ArrayList;
import java.util.List;

/**
 * MergeContext 提取器 — 从 SQL AST 中提取排序和分页信息
 *
 * @author spec
 * @since 2026-07-21
 */
public final class MergeContextExtractor {

    private MergeContextExtractor() {
    }

    /**
     * 从 SELECT 语句中提取归并上下文
     *
     * @param stmt 已解析的 SQL 语句
     * @return MergeContext，非 SELECT 返回空上下文
     */
    public static MergeContext extract(com.alibaba.druid.sql.ast.SQLStatement stmt) {
        if (!(stmt instanceof SQLSelectStatement)) {
            return new MergeContext(null, 0, 0);
        }

        MySqlSelectQueryBlock queryBlock = (MySqlSelectQueryBlock)
                ((SQLSelectStatement) stmt).getSelect().getQuery();

        // 提取 ORDER BY
        List<MergeContext.OrderItem> orderItems = extractOrderBy(queryBlock.getOrderBy());

        // 提取 LIMIT
        long offset = 0;
        long rowCount = 0;
        if (queryBlock.getLimit() != null) {
            offset = parseLong(queryBlock.getLimit().getOffset());
            rowCount = parseLong(queryBlock.getLimit().getRowCount());
        }

        return new MergeContext(orderItems, offset, rowCount);
    }

    /**
     * 提取 ORDER BY 列
     */
    private static List<MergeContext.OrderItem> extractOrderBy(SQLOrderBy orderBy) {
        if (orderBy == null) {
            return new ArrayList<>();
        }
        List<MergeContext.OrderItem> items = new ArrayList<>();
        for (SQLSelectOrderByItem item : orderBy.getItems()) {
            String column = extractColumnName(item.getExpr());
            if (column != null) {
                boolean ascending = item.getType() != com.alibaba.druid.sql.ast.SQLOrderingSpecification.DESC;
                items.add(new MergeContext.OrderItem(column, ascending));
            }
        }
        return items;
    }

    /**
     * 从 SQLExpr 提取列名
     */
    private static String extractColumnName(SQLExpr expr) {
        if (expr instanceof com.alibaba.druid.sql.ast.expr.SQLIdentifierExpr) {
            return ((com.alibaba.druid.sql.ast.expr.SQLIdentifierExpr) expr).getName();
        }
        if (expr instanceof com.alibaba.druid.sql.ast.expr.SQLPropertyExpr) {
            return ((com.alibaba.druid.sql.ast.expr.SQLPropertyExpr) expr).getName();
        }
        return null;
    }

    /**
     * 从 SQLExpr 解析 long
     */
    private static long parseLong(SQLExpr expr) {
        if (expr == null) {
            return 0;
        }
        if (expr instanceof SQLIntegerExpr) {
            return ((SQLIntegerExpr) expr).getNumber().longValue();
        }
        if (expr instanceof SQLValuableExpr) {
            Object val = ((SQLValuableExpr) expr).getValue();
            if (val instanceof Number) {
                return ((Number) val).longValue();
            }
        }
        return 0;
    }
}
