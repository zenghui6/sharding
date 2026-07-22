package com.sharding.api;

import com.sharding.config.ShardingRule;
import com.sharding.engine.ShardingEngine;

import javax.sql.DataSource;
import java.io.PrintWriter;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.SQLFeatureNotSupportedException;
import java.util.logging.Logger;

/**
 * ShardingDataSource — 分片数据源，JDBC 入口
 *
 * <p>用户通过此 DataSource 获取 {@link ShardingConnection}，
 * 透明地使用分片功能。内部持有 {@link ShardingEngine} 编排流水线。</p>
 *
 * @author spec
 * @since 2026-07-21
 */
public final class ShardingDataSource implements DataSource {

    private final ShardingRule shardingRule;
    private final ShardingEngine shardingEngine;

    public ShardingDataSource(ShardingRule shardingRule) {
        this.shardingRule = shardingRule;
        this.shardingEngine = new ShardingEngine(shardingRule);
    }

    @Override
    public Connection getConnection() throws SQLException {
        return new ShardingConnection(shardingRule, shardingEngine);
    }

    @Override
    public Connection getConnection(String username, String password) throws SQLException {
        return getConnection();
    }

    @Override
    public <T> T unwrap(Class<T> iface) throws SQLException {
        if (iface.isInstance(this)) {
            return iface.cast(this);
        }
        throw new SQLException("Not a wrapper for " + iface);
    }

    @Override
    public boolean isWrapperFor(Class<?> iface) {
        return iface.isInstance(this);
    }

    @Override
    public PrintWriter getLogWriter() { return null; }

    @Override
    public void setLogWriter(PrintWriter out) { }

    @Override
    public void setLoginTimeout(int seconds) { }

    @Override
    public int getLoginTimeout() { return 0; }

    @Override
    public Logger getParentLogger() throws SQLFeatureNotSupportedException {
        throw new SQLFeatureNotSupportedException();
    }

    public ShardingRule getShardingRule() {
        return shardingRule;
    }
}
