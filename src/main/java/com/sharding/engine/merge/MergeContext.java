package com.sharding.engine.merge;

import java.util.Collections;
import java.util.List;

/**
 * 归并上下文 — 携带排序和分页信息
 *
 * <p>从原始 SQL 的 ORDER BY 和 LIMIT 子句提取，
 * 传递给归并引擎控制归并行为。</p>
 *
 * @author spec
 * @since 2026-07-21
 */
public final class MergeContext {

    /** ORDER BY 列列表（按顺序），空列表表示无排序 */
    private final List<OrderItem> orderItems;

    /** 分页 offset（跳过的行数） */
    private final long offset;

    /** 分页 count（返回的行数） */
    private final long rowCount;

    public MergeContext(List<OrderItem> orderItems, long offset, long rowCount) {
        this.orderItems = orderItems == null
                ? Collections.emptyList()
                : Collections.unmodifiableList(orderItems);
        this.offset = offset;
        this.rowCount = rowCount;
    }

    public List<OrderItem> getOrderItems() {
        return orderItems;
    }

    public long getOffset() {
        return offset;
    }

    public long getRowCount() {
        return rowCount;
    }

    /**
     * 是否有排序
     *
     * @return true 如果 ORDER BY 不为空
     */
    public boolean hasOrderBy() {
        return !orderItems.isEmpty();
    }

    /**
     * 是否有分页
     *
     * @return true 如果 offset > 0 或 rowCount > 0
     */
    public boolean hasPagination() {
        return offset > 0 || rowCount > 0;
    }

    /**
     * 归并策略：有排序用流式归并（PriorityQueue），无排序用迭代归并
     *
     * @return 归并策略类型
     */
    public MergeStrategy getMergeStrategy() {
        return hasOrderBy() ? MergeStrategy.STREAM : MergeStrategy.ITERATION;
    }

    /**
     * 排序项 — 列名 + 升序/降序
     */
    public static final class OrderItem {
        private final String column;
        private final boolean ascending;

        public OrderItem(String column, boolean ascending) {
            this.column = column;
            this.ascending = ascending;
        }

        public String getColumn() {
            return column;
        }

        public boolean isAscending() {
            return ascending;
        }
    }
}
