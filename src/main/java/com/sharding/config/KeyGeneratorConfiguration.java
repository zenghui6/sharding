package com.sharding.config;

import java.util.Properties;

/**
 * 主键生成器配置
 *
 * @author spec
 * @since 2026-07-21
 */
public final class KeyGeneratorConfiguration {

    /** 主键列名 */
    private final String column;

    /** 类型名（如 SNOWFLAKE）或全限定类名 */
    private final String type;

    /** 算法属性（如 worker-id） */
    private final Properties props;

    public KeyGeneratorConfiguration(String column, String type, Properties props) {
        this.column = column;
        this.type = type;
        this.props = props == null ? new Properties() : props;
    }

    public String getColumn() {
        return column;
    }

    public String getType() {
        return type;
    }

    public Properties getProps() {
        return props;
    }
}
