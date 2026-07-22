package com.sharding.engine.rewrite;

import com.sharding.config.DataNode;
import com.sharding.config.ShardingRule;
import com.sharding.config.TableRule;
import com.sharding.engine.routing.RoutingEngine;
import com.sharding.spi.PreciseShardingAlgorithm;
import com.sharding.spi.TypedSPIRegistry;
import com.sharding.strategy.StandardShardingStrategy;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;

import static org.junit.jupiter.api.Assertions.*;

/**
 * SQLRewriteEngine 单元测试
 */
class SQLRewriteEngineTest {

    private RoutingEngine routingEngine;
    private SQLRewriteEngine rewriteEngine;

    @BeforeEach
    void setUp() {
        List<DataNode> dataNodes = Arrays.asList(
                new DataNode("ds_0", "t_order_0"),
                new DataNode("ds_0", "t_order_1"),
                new DataNode("ds_1", "t_order_2"),
                new DataNode("ds_1", "t_order_3")
        );

        Properties props = new Properties();
        props.setProperty("sharding-count", "4");
        PreciseShardingAlgorithm<Long> algorithm =
                TypedSPIRegistry.newInstance(PreciseShardingAlgorithm.class, "MOD", props);

        StandardShardingStrategy strategy =
                new StandardShardingStrategy("user_id", algorithm, null);

        TableRule tableRule = new TableRule(
                "t_order", dataNodes, null, strategy, "id", null);

        Map<String, TableRule> tables = new HashMap<>();
        tables.put("t_order", tableRule);

        ShardingRule shardingRule = new ShardingRule(
                Collections.emptyMap(), tables, null);

        routingEngine = new RoutingEngine(shardingRule);
        rewriteEngine = new SQLRewriteEngine();
    }

    @Test
    void shouldRewriteTableNameForSelect() {
        RoutingEngine.RoutingResult result =
                routingEngine.route("SELECT * FROM t_order WHERE user_id = 1");

        List<PhysicalSQL> physicalSQLs = rewriteEngine.rewrite(result);

        assertEquals(1, physicalSQLs.size());
        // 1 % 4 = 1 → t_order_1
        PhysicalSQL physical = physicalSQLs.get(0);
        assertEquals("ds_0", physical.getDataSourceName());
        assertEquals("t_order_1", physical.getTableName());
        assertTrue(physical.getSql().contains("t_order_1"));
        assertFalse(physical.getSql().contains("t_order WHERE"));
    }

    @Test
    void shouldRewriteTableNameForBroadcast() {
        RoutingEngine.RoutingResult result =
                routingEngine.route("SELECT * FROM t_order");

        List<PhysicalSQL> physicalSQLs = rewriteEngine.rewrite(result);

        assertEquals(4, physicalSQLs.size());
        // 验证每条 SQL 都使用物理表名
        for (PhysicalSQL sql : physicalSQLs) {
            assertFalse(sql.getSql().matches(".*\\bt_order\\b(?!_)"));
            assertTrue(sql.getSql().contains(sql.getTableName()));
        }
    }

    @Test
    void shouldRewritePaginationLimit() {
        // LIMIT 10, 5 → LIMIT 0, 15
        RoutingEngine.RoutingResult result =
                routingEngine.route("SELECT * FROM t_order WHERE user_id = 1 LIMIT 10, 5");

        List<PhysicalSQL> physicalSQLs = rewriteEngine.rewrite(result);

        assertEquals(1, physicalSQLs.size());
        String sql = physicalSQLs.get(0).getSql();
        // 改写后应为 LIMIT 0, 15
        assertTrue(sql.contains("0"), "分页改写后应包含 offset 0: " + sql);
        assertTrue(sql.contains("15"), "分页改写后应包含 row count 15: " + sql);
    }

    @Test
    void shouldNotRewritePaginationWithoutOffset() {
        // LIMIT 5 (无 offset) → 不改写
        RoutingEngine.RoutingResult result =
                routingEngine.route("SELECT * FROM t_order WHERE user_id = 1 LIMIT 5");

        List<PhysicalSQL> physicalSQLs = rewriteEngine.rewrite(result);

        assertEquals(1, physicalSQLs.size());
        String sql = physicalSQLs.get(0).getSql();
        assertTrue(sql.contains("5"), "无 offset 的 LIMIT 不应改写: " + sql);
    }

    @Test
    void shouldRewriteDeleteStatement() {
        RoutingEngine.RoutingResult result =
                routingEngine.route("DELETE FROM t_order WHERE user_id = 3");

        List<PhysicalSQL> physicalSQLs = rewriteEngine.rewrite(result);

        assertEquals(1, physicalSQLs.size());
        // 3 % 4 = 3 → t_order_3
        assertEquals("t_order_3", physicalSQLs.get(0).getTableName());
        assertTrue(physicalSQLs.get(0).getSql().contains("t_order_3"));
    }

    @Test
    void shouldGenerateMultiplePhysicalSQLsForInCondition() {
        RoutingEngine.RoutingResult result =
                routingEngine.route("SELECT * FROM t_order WHERE user_id IN (1, 2)");

        List<PhysicalSQL> physicalSQLs = rewriteEngine.rewrite(result);

        assertEquals(2, physicalSQLs.size());
        // 验证每条 SQL 有不同的物理表名
        assertTrue(physicalSQLs.stream()
                .anyMatch(sql -> sql.getTableName().equals("t_order_1")));
        assertTrue(physicalSQLs.stream()
                .anyMatch(sql -> sql.getTableName().equals("t_order_2")));
    }
}
