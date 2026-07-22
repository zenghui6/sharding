package com.sharding.engine.execute;

import com.sharding.engine.rewrite.PhysicalSQL;
import com.sharding.exception.ShardingException;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 执行引擎 — 串行执行物理 SQL，快速失败时清理已打开资源
 *
 * <p>同步串行执行，连接保持打开（内存限制模式）。
 * 任一执行失败时，立即关闭已打开的 Statement 和 Connection，
 * 然后抛出异常（快速失败策略）。</p>
 *
 * @author spec
 * @since 2026-07-21
 */
public final class ExecutionEngine {

    private final Map<String, DataSource> dataSources;

    public ExecutionEngine(Map<String, DataSource> dataSources) {
        this.dataSources = dataSources;
    }

    /**
     * 执行物理 SQL 列表
     *
     * @param physicalSQLs 物理执行单元列表
     * @return 每条 SQL 的执行结果（ResultSet 列表）
     * @throws SQLException 执行失败时抛出
     */
    public List<ResultSet> execute(List<PhysicalSQL> physicalSQLs) throws SQLException {
        List<ResultSet> resultSets = new ArrayList<>();
        List<Statement> statements = new ArrayList<>();
        List<Connection> connections = new ArrayList<>();

        try {
            for (PhysicalSQL physicalSQL : physicalSQLs) {
                DataSource dataSource = dataSources.get(physicalSQL.getDataSourceName());
                if (dataSource == null) {
                    throw new ShardingException("未找到数据源: " + physicalSQL.getDataSourceName());
                }

                Connection conn = dataSource.getConnection();
                connections.add(conn);

                Statement stmt = conn.createStatement(
                        ResultSet.TYPE_FORWARD_ONLY, ResultSet.CONCUR_READ_ONLY);
                statements.add(stmt);

                boolean hasResultSet = stmt.execute(physicalSQL.getSql());
                if (hasResultSet) {
                    resultSets.add(stmt.getResultSet());
                }
            }
            return resultSets;
        } catch (SQLException | RuntimeException e) {
            // 快速失败：清理已打开的资源
            cleanup(statements, connections);
            throw e;
        }
    }

    /**
     * 执行更新 SQL（INSERT/UPDATE/DELETE），返回受影响行数总和
     *
     * @param physicalSQLs 物理执行单元列表
     * @return 受影响行数总和
     * @throws SQLException 执行失败时抛出
     */
    public int executeUpdate(List<PhysicalSQL> physicalSQLs) throws SQLException {
        int totalRows = 0;
        List<Statement> statements = new ArrayList<>();
        List<Connection> connections = new ArrayList<>();

        try {
            for (PhysicalSQL physicalSQL : physicalSQLs) {
                DataSource dataSource = dataSources.get(physicalSQL.getDataSourceName());
                if (dataSource == null) {
                    throw new ShardingException("未找到数据源: " + physicalSQL.getDataSourceName());
                }

                Connection conn = dataSource.getConnection();
                connections.add(conn);

                Statement stmt = conn.createStatement();
                statements.add(stmt);

                totalRows += stmt.executeUpdate(physicalSQL.getSql());
            }
            return totalRows;
        } catch (SQLException | RuntimeException e) {
            cleanup(statements, connections);
            throw e;
        }
    }

    /**
     * 清理已打开的 Statement 和 Connection
     */
    private void cleanup(List<Statement> statements, List<Connection> connections) {
        // 先关闭 Statement（级联关闭 ResultSet）
        for (Statement stmt : statements) {
            try {
                if (stmt != null) {
                    stmt.close();
                }
            } catch (SQLException ignored) {
                // 尽力关闭，忽略异常
            }
        }
        // 再关闭 Connection
        for (Connection conn : connections) {
            try {
                if (conn != null) {
                    conn.close();
                }
            } catch (SQLException ignored) {
                // 尽力关闭，忽略异常
            }
        }
    }
}
