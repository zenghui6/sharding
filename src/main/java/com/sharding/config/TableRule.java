package com.sharding.config;

import com.sharding.spi.KeyGenerator;
import com.sharding.strategy.ShardingStrategy;

import java.util.Collections;
import java.util.List;
import java.util.Objects;

/**
 * 表规则 — 单张逻辑表的分片配置
 *
 * <p>持有逻辑表名、展开后的物理数据节点列表、分库策略、分表策略和主键生成器。
 * 配置加载完成后不可变。</p>
 *
 * @author spec
 * @since 2026-07-21
 */
public final class TableRule {

    /** 逻辑表名 */
    private final String logicTable;

    /** 展开后的物理节点列表 */
    private final List<DataNode> actualDataNodes;

    /** 分库策略（可选，用 default） */
    private final ShardingStrategy databaseStrategy;

    /** 分表策略（可选） */
    private final ShardingStrategy tableStrategy;

    /** 主键列名 */
    private final String keyGeneratorColumn;

    /** 主键生成器实例 */
    private final KeyGenerator keyGenerator;

    public TableRule(String logicTable, List<DataNode> actualDataNodes,
                     ShardingStrategy databaseStrategy, ShardingStrategy tableStrategy,
                     String keyGeneratorColumn, KeyGenerator keyGenerator) {
        this.logicTable = logicTable;
        this.actualDataNodes = Collections.unmodifiableList(actualDataNodes);
        this.databaseStrategy = databaseStrategy;
        this.tableStrategy = tableStrategy;
        this.keyGeneratorColumn = keyGeneratorColumn;
        this.keyGenerator = keyGenerator;
    }

    public String getLogicTable() {
        return logicTable;
    }

    public List<DataNode> getActualDataNodes() {
        return actualDataNodes;
    }

    public ShardingStrategy getDatabaseStrategy() {
        return databaseStrategy;
    }

    public ShardingStrategy getTableStrategy() {
        return tableStrategy;
    }

    public String getKeyGeneratorColumn() {
        return keyGeneratorColumn;
    }

    public KeyGenerator getKeyGenerator() {
        return keyGenerator;
    }
}
