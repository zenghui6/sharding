package com.sharding.engine.routing;

import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.Set;

/**
 * 路由单元 — 一个物理数据源 + 该数据源上的物理表集合
 *
 * <p>如 RouteUnit("ds_0", {"t_order_0"}) 表示在 ds_0 上执行针对 t_order_0 的 SQL。
 * 一个 SQLRouteResult 可包含多个 RouteUnit，表示需要跨库执行。</p>
 *
 * @author spec
 * @since 2026-07-21
 */
public final class RouteUnit {

    /** 物理数据源名 */
    private final String dataSourceName;

    /** 物理表名集合 */
    private final Set<String> tableNames;

    public RouteUnit(String dataSourceName, Set<String> tableNames) {
        this.dataSourceName = dataSourceName;
        this.tableNames = Collections.unmodifiableSet(new LinkedHashSet<>(tableNames));
    }

    public RouteUnit(String dataSourceName, String tableName) {
        this.dataSourceName = dataSourceName;
        Set<String> set = new LinkedHashSet<>();
        set.add(tableName);
        this.tableNames = Collections.unmodifiableSet(set);
    }

    public String getDataSourceName() {
        return dataSourceName;
    }

    public Set<String> getTableNames() {
        return tableNames;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (o == null || getClass() != o.getClass()) {
            return false;
        }
        RouteUnit routeUnit = (RouteUnit) o;
        return Objects.equals(dataSourceName, routeUnit.dataSourceName)
                && Objects.equals(tableNames, routeUnit.tableNames);
    }

    @Override
    public int hashCode() {
        return Objects.hash(dataSourceName, tableNames);
    }

    @Override
    public String toString() {
        return dataSourceName + ":" + tableNames;
    }
}
