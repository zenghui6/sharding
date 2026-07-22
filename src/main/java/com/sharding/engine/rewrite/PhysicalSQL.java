package com.sharding.engine.rewrite;

import java.util.Objects;

/**
 * 物理执行单元 — 一个数据源上的一条物理 SQL
 *
 * <p>改写引擎将逻辑 SQL 按路由结果改写后，
 * 为每个目标物理表生成一条 PhysicalSQL。</p>
 *
 * @author spec
 * @since 2026-07-21
 */
public final class PhysicalSQL {

    /** 物理数据源名 */
    private final String dataSourceName;

    /** 改写后的物理 SQL */
    private final String sql;

    /** 对应的物理表名 */
    private final String tableName;

    public PhysicalSQL(String dataSourceName, String sql, String tableName) {
        this.dataSourceName = dataSourceName;
        this.sql = sql;
        this.tableName = tableName;
    }

    public String getDataSourceName() {
        return dataSourceName;
    }

    public String getSql() {
        return sql;
    }

    public String getTableName() {
        return tableName;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (o == null || getClass() != o.getClass()) {
            return false;
        }
        PhysicalSQL that = (PhysicalSQL) o;
        return Objects.equals(dataSourceName, that.dataSourceName)
                && Objects.equals(sql, that.sql)
                && Objects.equals(tableName, that.tableName);
    }

    @Override
    public int hashCode() {
        return Objects.hash(dataSourceName, sql, tableName);
    }

    @Override
    public String toString() {
        return "[" + dataSourceName + "] " + sql;
    }
}
