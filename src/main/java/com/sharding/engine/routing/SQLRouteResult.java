package com.sharding.engine.routing;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * SQL 路由结果
 *
 * <p>路由引擎的输出，包含路由类型和路由单元列表。
 * 改写引擎和执行引擎消费此结果。</p>
 *
 * @author spec
 * @since 2026-07-21
 */
public final class SQLRouteResult {

    /** 路由类型 */
    private final RouteType routeType;

    /** 逻辑表名（用于改写时替换） */
    private final String logicTable;

    /** 路由单元列表 */
    private final List<RouteUnit> routeUnits;

    public SQLRouteResult(RouteType routeType, String logicTable) {
        this.routeType = routeType;
        this.logicTable = logicTable;
        this.routeUnits = new ArrayList<>();
    }

    public RouteType getRouteType() {
        return routeType;
    }

    public String getLogicTable() {
        return logicTable;
    }

    public List<RouteUnit> getRouteUnits() {
        return Collections.unmodifiableList(routeUnits);
    }

    public void addRouteUnit(RouteUnit unit) {
        routeUnits.add(unit);
    }

    /**
     * 获取所有涉及的数据源名
     *
     * @return 数据源名列表
     */
    public List<String> getDataSourceNames() {
        List<String> names = new ArrayList<>();
        for (RouteUnit unit : routeUnits) {
            names.add(unit.getDataSourceName());
        }
        return names;
    }
}
