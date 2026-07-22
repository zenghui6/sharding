package com.sharding.engine;

import java.util.Iterator;

/**
 * 查询结果 — 归并后的迭代器 + 列名数组
 *
 * @author spec
 * @since 2026-07-21
 */
public final class QueryResult {

    private final Iterator<Object[]> rows;
    private final String[] columnNames;

    public QueryResult(Iterator<Object[]> rows, String[] columnNames) {
        this.rows = rows;
        this.columnNames = columnNames;
    }

    public Iterator<Object[]> getRows() {
        return rows;
    }

    public String[] getColumnNames() {
        return columnNames;
    }
}
