package com.sharding.engine;

import com.sharding.api.ShardingDataSource;
import com.sharding.config.DataNode;
import com.sharding.config.ShardingRule;
import com.sharding.config.TableRule;
import com.sharding.spi.KeyGenerator;
import com.sharding.spi.PreciseShardingAlgorithm;
import com.sharding.spi.TypedSPIRegistry;
import com.sharding.strategy.StandardShardingStrategy;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 端到端集成测试 — 使用 H2 内存数据库验证完整流水线
 */
class ShardingIntegrationTest {

    private static Map<String, DataSource> dataSources;
    private ShardingDataSource shardingDataSource;

    @BeforeAll
    static void initDatabases() throws SQLException {
        dataSources = new LinkedHashMap<>();

        // 创建 2 个 H2 内存数据库
        for (int i = 0; i < 2; i++) {
            JdbcDataSource ds = new JdbcDataSource();
            ds.setURL("jdbc:h2:mem:ds_" + i + ";DB_CLOSE_DELAY=-1");
            ds.setUser("sa");
            ds.setPassword("");
            dataSources.put("ds_" + i, ds);
        }

        // 在每个库中创建 2 张分表
        for (int ds = 0; ds < 2; ds++) {
            try (Connection conn = dataSources.get("ds_" + ds).getConnection();
                 Statement stmt = conn.createStatement()) {
                for (int t = 0; t < 2; t++) {
                    int physicalIndex = ds * 2 + t;
                    stmt.execute("CREATE TABLE t_order_" + physicalIndex
                            + " (id BIGINT PRIMARY KEY, user_id BIGINT, order_name VARCHAR(100))");
                }
            }
        }
    }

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

        TableRule tableRule = new TableRule("t_order", dataNodes, null, strategy, null, null);

        Map<String, TableRule> tables = new HashMap<>();
        tables.put("t_order", tableRule);

        ShardingRule shardingRule = new ShardingRule(dataSources, tables, null);
        shardingDataSource = new ShardingDataSource(shardingRule);
    }

    @BeforeEach
    void cleanTables() throws SQLException {
        // 清理所有物理表中的数据，确保测试隔离
        for (int ds = 0; ds < 2; ds++) {
            try (Connection conn = dataSources.get("ds_" + ds).getConnection();
                 Statement stmt = conn.createStatement()) {
                for (int t = 0; t < 2; t++) {
                    int physicalIndex = ds * 2 + t;
                    stmt.execute("DELETE FROM t_order_" + physicalIndex);
                }
            }
        }
    }

    @Test
    void shouldInsertAndQueryByShardingKey() throws SQLException {
        try (Connection conn = shardingDataSource.getConnection();
             Statement stmt = conn.createStatement()) {

            // 插入到不同分片（使用逻辑表名，sharding 引擎自动路由）
            stmt.execute("INSERT INTO t_order (id, user_id, order_name) VALUES (1, 0, 'order_0')");
            stmt.execute("INSERT INTO t_order (id, user_id, order_name) VALUES (2, 1, 'order_1')");
            stmt.execute("INSERT INTO t_order (id, user_id, order_name) VALUES (3, 2, 'order_2')");
            stmt.execute("INSERT INTO t_order (id, user_id, order_name) VALUES (4, 3, 'order_3')");

            // 精确查询：user_id = 1 → t_order_1
            try (ResultSet rs = stmt.executeQuery("SELECT * FROM t_order WHERE user_id = 1")) {
                assertTrue(rs.next());
                assertEquals(2, rs.getLong("id"));
                assertEquals(1, rs.getLong("user_id"));
                assertEquals("order_1", rs.getString("order_name"));
                assertFalse(rs.next());
            }
        }
    }

    @Test
    void shouldBroadcastQueryWhenNoShardingKey() throws SQLException {
        try (Connection conn = shardingDataSource.getConnection();
             Statement stmt = conn.createStatement()) {

            stmt.execute("INSERT INTO t_order (id, user_id, order_name) VALUES (10, 0, 'a')");
            stmt.execute("INSERT INTO t_order (id, user_id, order_name) VALUES (30, 2, 'c')");

            // 广播查询：无分片键
            try (ResultSet rs = stmt.executeQuery("SELECT * FROM t_order")) {
                int count = 0;
                while (rs.next()) {
                    count++;
                }
                assertEquals(2, count);
            }
        }
    }

    @Test
    void shouldQueryWithInCondition() throws SQLException {
        try (Connection conn = shardingDataSource.getConnection();
             Statement stmt = conn.createStatement()) {

            stmt.execute("INSERT INTO t_order (id, user_id, order_name) VALUES (1, 0, 'a')");
            stmt.execute("INSERT INTO t_order (id, user_id, order_name) VALUES (2, 1, 'b')");
            stmt.execute("INSERT INTO t_order (id, user_id, order_name) VALUES (3, 2, 'c')");

            // IN 查询：user_id IN (0, 2) → t_order_0 + t_order_2
            try (ResultSet rs = stmt.executeQuery(
                    "SELECT * FROM t_order WHERE user_id IN (0, 2) ORDER BY user_id")) {
                assertTrue(rs.next());
                assertEquals(0, rs.getLong("user_id"));
                assertTrue(rs.next());
                assertEquals(2, rs.getLong("user_id"));
                assertFalse(rs.next());
            }
        }
    }

    /**
     * 创建带 KeyGenerator 的 ShardingDataSource（用于主键自动生成测试）
     */
    private ShardingDataSource createDataSourceWithKeyGenerator() {
        List<DataNode> dataNodes = Arrays.asList(
                new DataNode("ds_0", "t_order_0"),
                new DataNode("ds_0", "t_order_1"),
                new DataNode("ds_1", "t_order_2"),
                new DataNode("ds_1", "t_order_3")
        );

        Properties modProps = new Properties();
        modProps.setProperty("sharding-count", "4");
        PreciseShardingAlgorithm<Long> algorithm =
                TypedSPIRegistry.newInstance(PreciseShardingAlgorithm.class, "MOD", modProps);

        StandardShardingStrategy strategy =
                new StandardShardingStrategy("user_id", algorithm, null);

        Properties snowflakeProps = new Properties();
        snowflakeProps.setProperty("worker-id", "0");
        KeyGenerator keyGenerator =
                TypedSPIRegistry.newInstance(KeyGenerator.class, "SNOWFLAKE", snowflakeProps);

        TableRule tableRule = new TableRule("t_order", dataNodes, null, strategy,
                "id", keyGenerator);

        Map<String, TableRule> tables = new HashMap<>();
        tables.put("t_order", tableRule);

        ShardingRule shardingRule = new ShardingRule(dataSources, tables, null);
        return new ShardingDataSource(shardingRule);
    }

    @Test
    void shouldAutoGenerateKeyWhenNotIncluded() throws SQLException {
        ShardingDataSource keyGenDataSource = createDataSourceWithKeyGenerator();
        try (Connection conn = keyGenDataSource.getConnection();
             Statement stmt = conn.createStatement()) {

            // INSERT 不包含主键列 id，中间件应自动生成 Snowflake 主键
            stmt.execute("INSERT INTO t_order (user_id, order_name) VALUES (1, 'auto_key_1')");
            stmt.execute("INSERT INTO t_order (user_id, order_name) VALUES (2, 'auto_key_2')");

            // 查询验证：主键应被自动填充（正数 Snowflake ID）
            try (ResultSet rs = stmt.executeQuery(
                    "SELECT * FROM t_order WHERE user_id = 1 ORDER BY id")) {
                assertTrue(rs.next());
                long generatedId = rs.getLong("id");
                assertTrue(generatedId > 0, "Snowflake 主键应为正数, 实际: " + generatedId);
                assertEquals(1, rs.getLong("user_id"));
                assertEquals("auto_key_1", rs.getString("order_name"));
                assertFalse(rs.next());
            }
        }
    }

    @Test
    void shouldReplaceNullKeyWithGeneratedKey() throws SQLException {
        ShardingDataSource keyGenDataSource = createDataSourceWithKeyGenerator();
        try (Connection conn = keyGenDataSource.getConnection();
             Statement stmt = conn.createStatement()) {

            // INSERT 显式指定 id 列但值为 NULL，中间件应替换为生成的主键
            stmt.execute("INSERT INTO t_order (id, user_id, order_name) VALUES (NULL, 0, 'null_key')");

            // 查询验证：NULL 应被替换为有效 Snowflake ID
            try (ResultSet rs = stmt.executeQuery(
                    "SELECT * FROM t_order WHERE user_id = 0")) {
                assertTrue(rs.next());
                long generatedId = rs.getLong("id");
                assertTrue(generatedId > 0, "NULL 主键应被替换为 Snowflake ID, 实际: " + generatedId);
                assertEquals(0, rs.getLong("user_id"));
                assertEquals("null_key", rs.getString("order_name"));
                assertFalse(rs.next());
            }
        }
    }

    @AfterAll
    static void cleanup() throws SQLException {
        for (DataSource ds : dataSources.values()) {
            try (Connection conn = ds.getConnection();
                 Statement stmt = conn.createStatement()) {
                for (int i = 0; i < 4; i++) {
                    stmt.execute("DROP TABLE IF EXISTS t_order_" + i);
                }
            }
        }
    }
}
