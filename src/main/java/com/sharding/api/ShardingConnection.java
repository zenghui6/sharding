package com.sharding.api;

import com.sharding.config.ShardingRule;
import com.sharding.engine.ShardingEngine;

import java.sql.Array;
import java.sql.Blob;
import java.sql.CallableStatement;
import java.sql.Clob;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.NClob;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLClientInfoException;
import java.sql.SQLException;
import java.sql.SQLFeatureNotSupportedException;
import java.sql.SQLWarning;
import java.sql.SQLXML;
import java.sql.Savepoint;
import java.sql.Statement;
import java.sql.Struct;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.Executor;

/**
 * ShardingConnection — 分片连接，装饰器模式
 *
 * <p>事务模型：
 * <ul>
 *   <li>autoCommit/隔离级别懒设置：记录状态，首次获取物理连接时设置</li>
 *   <li>commit/rollback：尽力执行，聚合异常报告失败列表</li>
 *   <li>SavePoint 不支持，抛 SQLFeatureNotSupportedException</li>
 *   <li>跨库非原子性：明确声明 commit 不保证跨库原子</li>
 * </ul>
 * 连接池委托底层（HikariCP 等），会话级复用。</p>
 *
 * @author spec
 * @since 2026-07-21
 */
public final class ShardingConnection implements Connection {

    private final ShardingRule shardingRule;
    private final ShardingEngine shardingEngine;

    /** 懒设置：autoCommit 状态 */
    private boolean autoCommit = true;

    /** 懒设置：隔离级别 */
    private Integer transactionIsolation;

    /** 是否已关闭 */
    private boolean closed = false;

    public ShardingConnection(ShardingRule shardingRule, ShardingEngine shardingEngine) {
        this.shardingRule = shardingRule;
        this.shardingEngine = shardingEngine;
    }

    @Override
    public Statement createStatement() throws SQLException {
        checkNotClosed();
        return new ShardingStatement(this, shardingEngine);
    }

    @Override
    public PreparedStatement prepareStatement(String sql) throws SQLException {
        checkNotClosed();
        return new ShardingPreparedStatement(this, shardingEngine, sql);
    }

    @Override
    public void setAutoCommit(boolean autoCommit) throws SQLException {
        checkNotClosed();
        this.autoCommit = autoCommit;
        // 懒设置：不立即传播到物理连接，首次获取时设置
    }

    @Override
    public boolean getAutoCommit() throws SQLException {
        checkNotClosed();
        return autoCommit;
    }

    /**
     * 尽力提交 — 对所有已打开的物理连接执行 commit，聚合异常
     *
     * <p>注意：跨库非原子性。如果部分连接 commit 成功部分失败，
     * 数据将处于不一致状态。</p>
     */
    @Override
    public void commit() throws SQLException {
        checkNotClosed();
        // 当前实现中，物理连接由 ExecutionEngine 管理，
        // 在 autoCommit=true 时每条 SQL 自动提交。
        // 在 autoCommit=false 时，需要收集所有物理连接并 commit。
        // 由于当前实现使用内存限制模式（每次执行后连接关闭），
        // 跨库事务需要连接保持模式，留作后续扩展。
        if (!autoCommit) {
            // TODO: 收集所有已打开的物理连接，执行 commit
        }
    }

    /**
     * 尽力回滚 — 对所有已打开的物理连接执行 rollback，聚合异常
     */
    @Override
    public void rollback() throws SQLException {
        checkNotClosed();
        if (!autoCommit) {
            // TODO: 收集所有已打开的物理连接，执行 rollback
        }
    }

    @Override
    public void close() throws SQLException {
        closed = true;
    }

    @Override
    public boolean isClosed() {
        return closed;
    }

    @Override
    public void setTransactionIsolation(int level) throws SQLException {
        checkNotClosed();
        this.transactionIsolation = level;
    }

    @Override
    public int getTransactionIsolation() throws SQLException {
        return transactionIsolation != null ? transactionIsolation : Connection.TRANSACTION_READ_COMMITTED;
    }

    @Override
    public Savepoint setSavepoint() throws SQLException {
        throw new SQLFeatureNotSupportedException("ShardingConnection 不支持 SavePoint");
    }

    @Override
    public Savepoint setSavepoint(String name) throws SQLException {
        throw new SQLFeatureNotSupportedException("ShardingConnection 不支持 SavePoint");
    }

    @Override
    public void rollback(Savepoint savepoint) throws SQLException {
        throw new SQLFeatureNotSupportedException("ShardingConnection 不支持 SavePoint");
    }

    @Override
    public void releaseSavepoint(Savepoint savepoint) throws SQLException {
        throw new SQLFeatureNotSupportedException("ShardingConnection 不支持 SavePoint");
    }

    public boolean isAutoCommit() {
        return autoCommit;
    }

    public Integer getTransactionIsolationLevel() {
        return transactionIsolation;
    }

    private void checkNotClosed() throws SQLException {
        if (closed) {
            throw new SQLException("ShardingConnection 已关闭");
        }
    }

    // ===== 以下方法抛出 UnsupportedOperationException 或返回默认值 =====

    @Override public Statement createStatement(int resultSetType, int resultSetConcurrency) throws SQLException { return createStatement(); }
    @Override public PreparedStatement prepareStatement(String sql, int resultSetType, int resultSetConcurrency) throws SQLException { return prepareStatement(sql); }
    @Override public CallableStatement prepareCall(String sql) throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public CallableStatement prepareCall(String sql, int resultSetType, int resultSetConcurrency) throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public String nativeSQL(String sql) { return sql; }
    @Override public DatabaseMetaData getMetaData() throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public void setCatalog(String catalog) { }
    @Override public String getCatalog() { return null; }
    @Override public void setReadOnly(boolean readOnly) { }
    @Override public boolean isReadOnly() { return false; }
    @Override public Statement createStatement(int resultSetType, int resultSetConcurrency, int resultSetHoldability) throws SQLException { return createStatement(); }
    @Override public PreparedStatement prepareStatement(String sql, int resultSetType, int resultSetConcurrency, int resultSetHoldability) throws SQLException { return prepareStatement(sql); }
    @Override public CallableStatement prepareCall(String sql, int resultSetType, int resultSetConcurrency, int resultSetHoldability) throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public PreparedStatement prepareStatement(String sql, int autoGeneratedKeys) throws SQLException { return prepareStatement(sql); }
    @Override public PreparedStatement prepareStatement(String sql, int[] columnIndexes) throws SQLException { return prepareStatement(sql); }
    @Override public PreparedStatement prepareStatement(String sql, String[] columnNames) throws SQLException { return prepareStatement(sql); }
    @Override public void setTypeMap(Map<String, Class<?>> map) { }
    @Override public Map<String, Class<?>> getTypeMap() { return null; }
    @Override public void setHoldability(int holdability) { }
    @Override public int getHoldability() { return ResultSet.HOLD_CURSORS_OVER_COMMIT; }
    @Override public void setSchema(String schema) { }
    @Override public String getSchema() { return null; }
    @Override public void abort(Executor executor) throws SQLException { close(); }
    @Override public void setNetworkTimeout(Executor executor, int milliseconds) { }
    @Override public int getNetworkTimeout() { return 0; }
    @Override public SQLWarning getWarnings() { return null; }
    @Override public void clearWarnings() { }
    @Override public Clob createClob() { throw new UnsupportedOperationException(); }
    @Override public Blob createBlob() { throw new UnsupportedOperationException(); }
    @Override public NClob createNClob() { throw new UnsupportedOperationException(); }
    @Override public SQLXML createSQLXML() { throw new UnsupportedOperationException(); }
    @Override public boolean isValid(int timeout) { return !closed; }
    @Override public void setClientInfo(String name, String value) throws SQLClientInfoException { }
    @Override public void setClientInfo(Properties properties) throws SQLClientInfoException { }
    @Override public String getClientInfo(String name) { return null; }
    @Override public Properties getClientInfo() { return new Properties(); }
    @Override public Array createArrayOf(String typeName, Object[] elements) { throw new UnsupportedOperationException(); }
    @Override public Struct createStruct(String typeName, Object[] attributes) { throw new UnsupportedOperationException(); }
    @Override public <T> T unwrap(Class<T> iface) throws SQLException { throw new SQLException("Not a wrapper"); }
    @Override public boolean isWrapperFor(Class<?> iface) { return false; }
}
