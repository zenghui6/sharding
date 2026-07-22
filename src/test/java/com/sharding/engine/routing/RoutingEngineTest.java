package com.sharding.engine.routing;

import com.sharding.config.DataNode;
import com.sharding.config.ShardingRule;
import com.sharding.config.TableRule;
import com.sharding.spi.TypedSPIRegistry;
import com.sharding.spi.PreciseShardingAlgorithm;
import com.sharding.spi.builtin.ModShardingAlgorithm;
import com.sharding.strategy.StandardShardingStrategy;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;

import static org.junit.jupiter.api.Assertions.*;

/**
 * RoutingEngine 单元测试
 */
class RoutingEngineTest {

    private RoutingEngine routingEngine;
    private List<DataNode> dataNodes;

    @BeforeEach
    void setUp() {
        dataNodes = Arrays.asList(
                new DataNode("ds_0", "t_order_0"),
                new DataNode("ds_0", "t_order_1"),
                new DataNode("ds_1", "t_order_2"),
                new DataNode("ds_1", "t_order_3")
        );

        // MOD 算法，4 个分片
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
    }

    @Test
    void shouldRouteSelectByEqCondition() {
        // user_id = 1 → 1 % 4 = 1 → t_order_1 (ds_0)
        RoutingEngine.RoutingResult result =
                routingEngine.route("SELECT * FROM t_order WHERE user_id = 1");

        SQLRouteResult routeResult = result.getRouteResult();
        assertEquals(RouteType.PRECISE, routeResult.getRouteType());
        assertEquals(1, routeResult.getRouteUnits().size());
        assertEquals("ds_0", routeResult.getRouteUnits().get(0).getDataSourceName());
        assertTrue(routeResult.getRouteUnits().get(0).getTableNames().contains("t_order_1"));
    }

    @Test
    void shouldRouteSelectByEqConditionToDifferentShard() {
        // user_id = 7 → 7 % 4 = 3 → t_order_3 (ds_1)
        RoutingEngine.RoutingResult result =
                routingEngine.route("SELECT * FROM t_order WHERE user_id = 7");

        SQLRouteResult routeResult = result.getRouteResult();
        assertEquals(RouteType.PRECISE, routeResult.getRouteType());
        assertEquals(1, routeResult.getRouteUnits().size());
        assertEquals("ds_1", routeResult.getRouteUnits().get(0).getDataSourceName());
        assertTrue(routeResult.getRouteUnits().get(0).getTableNames().contains("t_order_3"));
    }

    @Test
    void shouldRouteSelectByInConditionToMultipleShards() {
        // user_id IN (1, 2) → t_order_1 (ds_0) + t_order_2 (ds_1)
        RoutingEngine.RoutingResult result =
                routingEngine.route("SELECT * FROM t_order WHERE user_id IN (1, 2)");

        SQLRouteResult routeResult = result.getRouteResult();
        assertEquals(RouteType.PRECISE, routeResult.getRouteType());
        assertEquals(2, routeResult.getRouteUnits().size());
        // ds_0 → t_order_1, ds_1 → t_order_2
        boolean foundDs0 = false, foundDs1 = false;
        for (RouteUnit unit : routeResult.getRouteUnits()) {
            if (unit.getDataSourceName().equals("ds_0")) {
                assertTrue(unit.getTableNames().contains("t_order_1"));
                foundDs0 = true;
            }
            if (unit.getDataSourceName().equals("ds_1")) {
                assertTrue(unit.getTableNames().contains("t_order_2"));
                foundDs1 = true;
            }
        }
        assertTrue(foundDs0 && foundDs1, "应路由到 ds_0 和 ds_1");
    }

    @Test
    void shouldBroadcastWhenNoShardingColumn() {
        RoutingEngine.RoutingResult result =
                routingEngine.route("SELECT * FROM t_order WHERE other_col = 'abc'");

        SQLRouteResult routeResult = result.getRouteResult();
        assertEquals(RouteType.BROADCAST, routeResult.getRouteType());
        assertEquals(2, routeResult.getRouteUnits().size()); // ds_0 + ds_1
    }

    @Test
    void shouldBroadcastWhenNoWhereClause() {
        RoutingEngine.RoutingResult result =
                routingEngine.route("SELECT * FROM t_order");

        SQLRouteResult routeResult = result.getRouteResult();
        assertEquals(RouteType.BROADCAST, routeResult.getRouteType());
        assertEquals(2, routeResult.getRouteUnits().size());
    }

    @Test
    void shouldHandleAndConditions() {
        // user_id = 4 AND other = 'x' → 4 % 4 = 0 → t_order_0
        RoutingEngine.RoutingResult result =
                routingEngine.route("SELECT * FROM t_order WHERE user_id = 4 AND other = 'x'");

        SQLRouteResult routeResult = result.getRouteResult();
        assertEquals(RouteType.PRECISE, routeResult.getRouteType());
        assertEquals(1, routeResult.getRouteUnits().size());
        assertTrue(routeResult.getRouteUnits().get(0).getTableNames().contains("t_order_0"));
    }

    @Test
    void shouldHandleDeleteStatement() {
        RoutingEngine.RoutingResult result =
                routingEngine.route("DELETE FROM t_order WHERE user_id = 5");

        SQLRouteResult routeResult = result.getRouteResult();
        assertEquals(RouteType.PRECISE, routeResult.getRouteType());
        // 5 % 4 = 1 → t_order_1
        assertTrue(routeResult.getRouteUnits().get(0).getTableNames().contains("t_order_1"));
    }

    @Test
    void shouldReturnParsedStatement() {
        RoutingEngine.RoutingResult result =
                routingEngine.route("SELECT * FROM t_order WHERE user_id = 1");

        assertNotNull(result.getSqlStatement());
    }

    @Test
    void shouldThrowForUnknownTable() {
        assertThrows(RuntimeException.class, () ->
                routingEngine.route("SELECT * FROM unknown_table WHERE id = 1"));
    }
}
