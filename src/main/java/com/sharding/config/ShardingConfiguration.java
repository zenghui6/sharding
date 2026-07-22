package com.sharding.config;

import com.sharding.exception.ShardingException;
import com.sharding.spi.KeyGenerator;
import com.sharding.spi.PreciseShardingAlgorithm;
import com.sharding.spi.TypedSPIRegistry;
import com.sharding.strategy.NoneShardingStrategy;
import com.sharding.strategy.ShardingStrategy;
import com.sharding.strategy.StandardShardingStrategy;
import org.yaml.snakeyaml.Yaml;

import javax.sql.DataSource;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;

/**
 * 分片配置加载器 — 从 YAML 加载配置并构建 ShardingRule
 *
 * <p>YAML 格式示例：
 * <pre>
 * dataSources:
 *   ds_0: { url: "jdbc:mysql://localhost:3306/db_0", username: root, password: "" }
 *   ds_1: { url: "jdbc:mysql://localhost:3306/db_1", username: root, password: "" }
 * tables:
 *   t_order:
 *     actualDataNodes: ds_${0..1}.t_order_${0..3}
 *     tableStrategy:
 *       type: STANDARD
 *       shardingColumn: user_id
 *       preciseAlgorithm:
 *         type: MOD
 *         props: { sharding-count: 4 }
 *     keyGenerator:
 *       column: id
 *       type: SNOWFLAKE
 *       props: { worker-id: 0 }
 * </pre>
 * 加载后执行 fail-fast 校验。</p>
 *
 * @author spec
 * @since 2026-07-21
 */
public final class ShardingConfiguration {

    private ShardingConfiguration() {
    }

    /**
     * 从 YAML 输入流加载 ShardingRule
     *
     * @param yamlStream YAML 输入流
     * @param dataSources 数据源映射（YAML 中只声明名称，实际 DataSource 由用户提供）
     * @return 构建好的 ShardingRule
     */
    @SuppressWarnings("unchecked")
    public static ShardingRule load(InputStream yamlStream, Map<String, DataSource> dataSources) {
        Yaml yaml = new Yaml();
        Map<String, Object> config = yaml.load(yamlStream);

        // 解析表规则
        Map<String, Object> tablesConfig = (Map<String, Object>) config.get("tables");
        Map<String, TableRule> tables = new LinkedHashMap<>();

        if (tablesConfig != null) {
            for (Map.Entry<String, Object> entry : tablesConfig.entrySet()) {
                String logicTable = entry.getKey();
                Map<String, Object> tableConfig = (Map<String, Object>) entry.getValue();
                TableRule tableRule = buildTableRule(logicTable, tableConfig);
                tables.put(logicTable, tableRule);
            }
        }

        // 校验
        validate(dataSources, tables);

        return new ShardingRule(dataSources, tables, null);
    }

    /**
     * 构建单张表的规则
     */
    @SuppressWarnings("unchecked")
    private static TableRule buildTableRule(String logicTable, Map<String, Object> config) {
        // 1. 展开 actualDataNodes
        String actualDataNodesExpr = (String) config.get("actualDataNodes");
        List<DataNode> dataNodes = expandDataNodes(actualDataNodesExpr);

        // 2. 构建分表策略
        ShardingStrategy tableStrategy = null;
        Map<String, Object> strategyConfig = (Map<String, Object>) config.get("tableStrategy");
        if (strategyConfig != null) {
            tableStrategy = buildStrategy(strategyConfig);
        }

        // 3. 构建主键生成器
        String keyColumn = null;
        KeyGenerator keyGenerator = null;
        Map<String, Object> keyGenConfig = (Map<String, Object>) config.get("keyGenerator");
        if (keyGenConfig != null) {
            keyColumn = (String) keyGenConfig.get("column");
            String keyType = (String) keyGenConfig.get("type");
            Map<String, Object> keyProps = (Map<String, Object>) keyGenConfig.get("props");
            Properties props = toProperties(keyProps);
            keyGenerator = TypedSPIRegistry.newInstance(KeyGenerator.class, keyType, props);
        }

        return new TableRule(logicTable, dataNodes, null, tableStrategy, keyColumn, keyGenerator);
    }

    /**
     * 构建分片策略
     */
    @SuppressWarnings("unchecked")
    private static ShardingStrategy buildStrategy(Map<String, Object> config) {
        String type = (String) config.get("type");
        if ("NONE".equals(type)) {
            return new NoneShardingStrategy();
        }
        if ("STANDARD".equals(type)) {
            String shardingColumn = (String) config.get("shardingColumn");
            Map<String, Object> preciseConfig = (Map<String, Object>) config.get("preciseAlgorithm");
            String algoType = (String) preciseConfig.get("type");
            Map<String, Object> algoProps = (Map<String, Object>) preciseConfig.get("props");
            Properties props = toProperties(algoProps);
            PreciseShardingAlgorithm<?> algorithm = TypedSPIRegistry.newInstance(
                    PreciseShardingAlgorithm.class, algoType, props);
            return new StandardShardingStrategy(shardingColumn, algorithm, null);
        }
        throw new ShardingException("不支持的分片策略类型: " + type);
    }

    /**
     * 展开行表达式为 DataNode 列表
     *
     * <p>如 "ds_${0..1}.t_order_${0..3}" → 8 个 DataNode</p>
     */
    private static List<DataNode> expandDataNodes(String expression) {
        List<DataNode> result = new ArrayList<>();
        List<String> expanded = InlineExpressionParser.expand(expression);
        for (String node : expanded) {
            String[] parts = node.split("\\.", 2);
            if (parts.length != 2) {
                throw new ShardingException("无效的数据节点表达式: " + node);
            }
            result.add(new DataNode(parts[0], parts[1]));
        }
        return result;
    }

    /**
     * fail-fast 校验
     */
    private static void validate(Map<String, DataSource> dataSources, Map<String, TableRule> tables) {
        if (dataSources == null || dataSources.isEmpty()) {
            throw new ShardingException("至少需要配置一个数据源");
        }
        for (TableRule tableRule : tables.values()) {
            if (tableRule.getActualDataNodes().isEmpty()) {
                throw new ShardingException("表 [" + tableRule.getLogicTable() + "] 没有配置实际数据节点");
            }
            for (DataNode node : tableRule.getActualDataNodes()) {
                if (!dataSources.containsKey(node.getDataSourceName())) {
                    throw new ShardingException("数据节点 " + node
                            + " 引用了未配置的数据源: " + node.getDataSourceName());
                }
            }
        }
    }

    /**
     * Map → Properties 转换
     */
    private static Properties toProperties(Map<String, Object> map) {
        Properties props = new Properties();
        if (map != null) {
            for (Map.Entry<String, Object> entry : map.entrySet()) {
                props.setProperty(entry.getKey(), String.valueOf(entry.getValue()));
            }
        }
        return props;
    }
}
