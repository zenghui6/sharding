package com.sharding.config;

import java.util.Objects;

/**
 * 数据节点 — 表示一个物理库中的一个物理表
 *
 * <p>如 dataSourceName="ds_0", tableName="t_order_1"
 * 表示 ds_0 数据源中的 t_order_1 表。
 * 一个逻辑表的所有物理节点由 {@link TableRule} 持有 List&lt;DataNode&gt; 表示。</p>
 *
 * @author spec
 * @since 2026-07-21
 */
public final class DataNode {

    /** 物理数据源名，如 "ds_0" */
    private final String dataSourceName;

    /** 物理表名，如 "t_order_1" */
    private final String tableName;

    public DataNode(String dataSourceName, String tableName) {
        this.dataSourceName = dataSourceName;
        this.tableName = tableName;
    }

    public String getDataSourceName() {
        return dataSourceName;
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
        DataNode dataNode = (DataNode) o;
        return Objects.equals(dataSourceName, dataNode.dataSourceName)
                && Objects.equals(tableName, dataNode.tableName);
    }

    @Override
    public int hashCode() {
        return Objects.hash(dataSourceName, tableName);
    }

    @Override
    public String toString() {
        return dataSourceName + "." + tableName;
    }
}
