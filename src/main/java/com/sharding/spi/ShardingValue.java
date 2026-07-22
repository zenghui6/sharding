package com.sharding.spi;

import java.util.Collection;
import java.util.Collections;

/**
 * 分片值 — 封装从 SQL WHERE 或 HintManager 提取的分片键信息
 *
 * <p>分精确分片值、范围分片值、Hint 分片值三种，
 * 由路由引擎提取后传给对应的分片算法。</p>
 *
 * @author spec
 * @since 2026-07-21
 */
public final class ShardingValue {

    private ShardingValue() {
    }

    /**
     * 精确分片值 — 处理 = 和 IN 条件
     */
    public static final class Precise<T extends Comparable<?>> {
        private final String column;
        private final T value;
        private final Collection<T> values;

        private Precise(String column, T value, Collection<T> values) {
            this.column = column;
            this.value = value;
            this.values = values;
        }

        public static <T extends Comparable<?>> Precise<T> of(String column, T value) {
            return new Precise<>(column, value, null);
        }

        public static <T extends Comparable<?>> Precise<T> of(String column, Collection<T> values) {
            return new Precise<>(column, null, values);
        }

        public String getColumn() {
            return column;
        }

        public T getValue() {
            return value;
        }

        public Collection<T> getValues() {
            return values == null ? Collections.emptyList() : values;
        }

        public boolean isSingleValue() {
            return value != null;
        }
    }

    /**
     * 范围分片值 — 处理 BETWEEN、>、< 条件
     */
    public static final class Range<T extends Comparable<?>> {
        private final String column;
        private final T lower;
        private final T upper;

        public Range(String column, T lower, T upper) {
            this.column = column;
            this.lower = lower;
            this.upper = upper;
        }

        public String getColumn() {
            return column;
        }

        public T getLower() {
            return lower;
        }

        public T getUpper() {
            return upper;
        }
    }

    /**
     * Hint 分片值 — 值来自 HintManager 而非 SQL
     */
    public static final class Hint {
        private final String column;
        private final Collection<Comparable<?>> values;

        public Hint(String column, Collection<Comparable<?>> values) {
            this.column = column;
            this.values = values;
        }

        public String getColumn() {
            return column;
        }

        public Collection<Comparable<?>> getValues() {
            return values;
        }
    }
}
