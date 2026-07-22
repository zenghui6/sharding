package com.sharding.config;

import com.sharding.exception.ShardingException;
import com.sharding.spi.KeyGenerator;
import com.sharding.spi.TypedSPIRegistry;
import com.sharding.strategy.StandardShardingStrategy;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;

import static org.junit.jupiter.api.Assertions.*;

/**
 * ShardingConfiguration 单元测试 — 验证 YAML 配置加载、行表达式展开和 fail-fast 校验
 */
class ShardingConfigurationTest {

    /**
     * 构建测试用 H2 数据源
     */
    private Map<String, DataSource> createTestDataSources() {
        Map<String, DataSource> dataSources = new LinkedHashMap<>();
        for (int i = 0; i < 2; i++) {
            JdbcDataSource ds = new JdbcDataSource();
            ds.setURL("jdbc:h2:mem:config_test_ds_" + i + ";DB_CLOSE_DELAY=-1");
            ds.setUser("sa");
            ds.setPassword("");
            dataSources.put("ds_" + i, ds);
        }
        return dataSources;
    }

    /**
     * 将 YAML 字符串转为 InputStream
     */
    private InputStream toInputStream(String yaml) {
        return new ByteArrayInputStream(yaml.getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void shouldLoadCompleteConfig() {
        String yaml = ""
                + "tables:\n"
                + "  t_order:\n"
                + "    actualDataNodes: ds_${0..1}.t_order_${0..3}\n"
                + "    tableStrategy:\n"
                + "      type: STANDARD\n"
                + "      shardingColumn: user_id\n"
                + "      preciseAlgorithm:\n"
                + "        type: MOD\n"
                + "        props: { sharding-count: 4 }\n"
                + "    keyGenerator:\n"
                + "      column: id\n"
                + "      type: SNOWFLAKE\n"
                + "      props: { worker-id: 0 }\n";

        ShardingRule rule = ShardingConfiguration.load(
                toInputStream(yaml), createTestDataSources());

        // 验证表规则
        TableRule tableRule = rule.getTableRule("t_order");
        assertNotNull(tableRule);
        assertEquals("t_order", tableRule.getLogicTable());

        // 验证物理节点展开（2 数据源 × 4 表 = 8 节点）
        // 展开顺序：ds_0 的所有表，然后 ds_1 的所有表
        List<DataNode> dataNodes = tableRule.getActualDataNodes();
        assertEquals(8, dataNodes.size());
        assertEquals("ds_0", dataNodes.get(0).getDataSourceName());
        assertEquals("t_order_0", dataNodes.get(0).getTableName());
        assertEquals("ds_0", dataNodes.get(3).getDataSourceName());
        assertEquals("t_order_3", dataNodes.get(3).getTableName());
        assertEquals("ds_1", dataNodes.get(4).getDataSourceName());
        assertEquals("t_order_0", dataNodes.get(4).getTableName());
        assertEquals("ds_1", dataNodes.get(7).getDataSourceName());
        assertEquals("t_order_3", dataNodes.get(7).getTableName());

        // 验证分片策略
        assertNotNull(tableRule.getTableStrategy());
        assertInstanceOf(StandardShardingStrategy.class, tableRule.getTableStrategy());
        assertEquals("user_id", tableRule.getTableStrategy().getShardingColumn());

        // 验证主键生成器
        assertNotNull(tableRule.getKeyGenerator());
        assertEquals("id", tableRule.getKeyGeneratorColumn());
        KeyGenerator keyGen = tableRule.getKeyGenerator();
        assertEquals("SNOWFLAKE", keyGen.getType());
    }

    @Test
    void shouldLoadConfigWithoutKeyGenerator() {
        String yaml = ""
                + "tables:\n"
                + "  t_order:\n"
                + "    actualDataNodes: ds_0.t_order_0\n"
                + "    tableStrategy:\n"
                + "      type: STANDARD\n"
                + "      shardingColumn: user_id\n"
                + "      preciseAlgorithm:\n"
                + "        type: MOD\n"
                + "        props: { sharding-count: 1 }\n";

        ShardingRule rule = ShardingConfiguration.load(
                toInputStream(yaml), createTestDataSources());

        TableRule tableRule = rule.getTableRule("t_order");
        assertNotNull(tableRule);
        assertNull(tableRule.getKeyGenerator());
        assertNull(tableRule.getKeyGeneratorColumn());
    }

    @Test
    void shouldLoadMultipleTables() {
        String yaml = ""
                + "tables:\n"
                + "  t_order:\n"
                + "    actualDataNodes: ds_0.t_order_0\n"
                + "    tableStrategy:\n"
                + "      type: STANDARD\n"
                + "      shardingColumn: user_id\n"
                + "      preciseAlgorithm:\n"
                + "        type: MOD\n"
                + "        props: { sharding-count: 1 }\n"
                + "  t_item:\n"
                + "    actualDataNodes: ds_1.t_item_0\n"
                + "    tableStrategy:\n"
                + "      type: STANDARD\n"
                + "      shardingColumn: order_id\n"
                + "      preciseAlgorithm:\n"
                + "        type: MOD\n"
                + "        props: { sharding-count: 1 }\n";

        ShardingRule rule = ShardingConfiguration.load(
                toInputStream(yaml), createTestDataSources());

        assertNotNull(rule.getTableRule("t_order"));
        assertNotNull(rule.getTableRule("t_item"));
        assertEquals(2, rule.getTables().size());
    }

    @Test
    void shouldExpandInlineExpressionCorrectly() {
        String yaml = ""
                + "tables:\n"
                + "  t_order:\n"
                + "    actualDataNodes: ds_${0..1}.t_order_${0..1}\n"
                + "    tableStrategy:\n"
                + "      type: STANDARD\n"
                + "      shardingColumn: user_id\n"
                + "      preciseAlgorithm:\n"
                + "        type: MOD\n"
                + "        props: { sharding-count: 2 }\n";

        ShardingRule rule = ShardingConfiguration.load(
                toInputStream(yaml), createTestDataSources());

        List<DataNode> nodes = rule.getTableRule("t_order").getActualDataNodes();
        assertEquals(4, nodes.size());
        // 验证笛卡尔积展开顺序
        assertEquals("ds_0", nodes.get(0).getDataSourceName());
        assertEquals("t_order_0", nodes.get(0).getTableName());
        assertEquals("ds_0", nodes.get(1).getDataSourceName());
        assertEquals("t_order_1", nodes.get(1).getTableName());
        assertEquals("ds_1", nodes.get(2).getDataSourceName());
        assertEquals("t_order_0", nodes.get(2).getTableName());
        assertEquals("ds_1", nodes.get(3).getDataSourceName());
        assertEquals("t_order_1", nodes.get(3).getTableName());
    }

    @Test
    void shouldThrowWhenNoDataSourceConfigured() {
        String yaml = ""
                + "tables:\n"
                + "  t_order:\n"
                + "    actualDataNodes: ds_0.t_order_0\n";

        ShardingException ex = assertThrows(ShardingException.class, () ->
                ShardingConfiguration.load(toInputStream(yaml), new LinkedHashMap<>()));
        assertTrue(ex.getMessage().contains("数据源"));
    }

    @Test
    void shouldThrowWhenDataNodeReferencesUnknownDataSource() {
        String yaml = ""
                + "tables:\n"
                + "  t_order:\n"
                + "    actualDataNodes: ds_99.t_order_0\n"
                + "    tableStrategy:\n"
                + "      type: STANDARD\n"
                + "      shardingColumn: user_id\n"
                + "      preciseAlgorithm:\n"
                + "        type: MOD\n"
                + "        props: { sharding-count: 1 }\n";

        ShardingException ex = assertThrows(ShardingException.class, () ->
                ShardingConfiguration.load(toInputStream(yaml), createTestDataSources()));
        assertTrue(ex.getMessage().contains("未配置的数据源"));
    }

    @Test
    void shouldInstantiateAlgorithmViaSPI() {
        // 验证 TypedSPIRegistry 能正确通过类型名实例化算法
        Properties props = new Properties();
        props.setProperty("sharding-count", "4");
        com.sharding.spi.PreciseShardingAlgorithm<?> algorithm = TypedSPIRegistry.newInstance(
                com.sharding.spi.PreciseShardingAlgorithm.class, "MOD", props);
        assertEquals("MOD", algorithm.getType());
    }

    @Test
    void shouldInstantiateKeyGeneratorViaSPI() {
        Properties props = new Properties();
        props.setProperty("worker-id", "1");
        KeyGenerator keyGen = TypedSPIRegistry.newInstance(
                KeyGenerator.class, "SNOWFLAKE", props);
        assertEquals("SNOWFLAKE", keyGen.getType());
        // 验证生成的主键为正数
        long key = (Long) keyGen.generateKey();
        assertTrue(key > 0);
    }
}
