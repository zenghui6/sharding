package com.sharding.config;

import com.sharding.strategy.NoneShardingStrategy;
import com.sharding.strategy.ShardingStrategy;

import javax.sql.DataSource;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 分片规则 — 顶层配置对象，不可变
 *
 * <p>持有所有数据源、表规则和默认分库策略。
 * 配置加载完成并校验通过后不可变，运行时不再校验。</p>
 *
 * @author spec
 * @since 2026-07-21
 */
public final class ShardingRule {

    /** 数据源名 → DataSource 映射 */
    private final Map<String, DataSource> dataSources;

    /** 逻辑表名 → 表规则 */
    private final Map<String, TableRule> tables;

    /** 默认分库策略（未配置的表使用） */
    private final ShardingStrategy defaultDatabaseStrategy;

    public ShardingRule(Map<String, DataSource> dataSources,
                        Map<String, TableRule> tables,
                        ShardingStrategy defaultDatabaseStrategy) {
        this.dataSources = Collections.unmodifiableMap(new LinkedHashMap<>(dataSources));
        this.tables = Collections.unmodifiableMap(new LinkedHashMap<>(tables));
        this.defaultDatabaseStrategy = defaultDatabaseStrategy == null
                ? new NoneShardingStrategy() : defaultDatabaseStrategy;
    }

    public Map<String, DataSource> getDataSources() {
        return dataSources;
    }

    public Map<String, TableRule> getTables() {
        return tables;
    }

    public TableRule getTableRule(String logicTable) {
        return tables.get(logicTable);
    }

    public ShardingStrategy getDefaultDatabaseStrategy() {
        return defaultDatabaseStrategy;
    }

    /**
     * 获取表的有效分库策略（优先用表级策略，没有则用默认策略）
     *
     * @param logicTable 逻辑表名
     * @return 分库策略
     */
    public ShardingStrategy getDatabaseStrategy(String logicTable) {
        TableRule tableRule = tables.get(logicTable);
        if (tableRule != null && tableRule.getDatabaseStrategy() != null) {
            return tableRule.getDatabaseStrategy();
        }
        return defaultDatabaseStrategy;
    }

    /**
     * 获取表的有效分表策略
     *
     * @param logicTable 逻辑表名
     * @return 分表策略，没有则返回 null
     */
    public ShardingStrategy getTableStrategy(String logicTable) {
        TableRule tableRule = tables.get(logicTable);
        return tableRule == null ? null : tableRule.getTableStrategy();
    }

    /**
     * 获取所有数据节点（所有表）
     *
     * @return 数据源名列表
     */
    public List<String> getDataSourceNames() {
        return Collections.unmodifiableList(
                new java.util.ArrayList<>(dataSources.keySet()));
    }
}
