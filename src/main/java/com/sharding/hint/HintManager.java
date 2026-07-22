package com.sharding.hint;

import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedList;
import java.util.Map;

/**
 * Hint 管理器 — 基于 ThreadLocal 的强制路由上下文
 *
 * <p>Hint 分片策略不从 SQL WHERE 提取分片键值，
 * 而是从此 ThreadLocal 上下文中获取。使用完毕必须调用 {@link #close()} 清理。</p>
 *
 * @author spec
 * @since 2026-07-21
 */
public final class HintManager implements AutoCloseable {

    private static final ThreadLocal<HintManager> HOLDER = new ThreadLocal<>();

    /** 逻辑表 → 分片值集合 */
    private final Map<String, Collection<Comparable<?>>> hintValues = new HashMap<>();

    private HintManager() {
    }

    /**
     * 创建并绑定 HintManager 到当前线程
     *
     * @return HintManager 实例
     */
    public static HintManager getInstance() {
        HintManager manager = HOLDER.get();
        if (manager == null) {
            manager = new HintManager();
            HOLDER.set(manager);
        }
        return manager;
    }

    /**
     * 获取当前线程绑定的 HintManager（不创建）
     *
     * @return HintManager 实例，未绑定返回 null
     */
    public static HintManager get() {
        return HOLDER.get();
    }

    /**
     * 设置 Hint 分片值
     *
     * @param logicTable 逻辑表名
     * @param values     分片值集合
     */
    public void addHintValue(String logicTable, Comparable<?>... values) {
        Collection<Comparable<?>> collection = hintValues.computeIfAbsent(
                logicTable, k -> new LinkedList<>());
        Collections.addAll(collection, values);
    }

    /**
     * 获取指定逻辑表的 Hint 分片值
     *
     * @param logicTable 逻辑表名
     * @return 分片值集合，无值返回空集合
     */
    public Collection<Comparable<?>> getHintValues(String logicTable) {
        return hintValues.getOrDefault(logicTable, Collections.emptyList());
    }

    @Override
    public void close() {
        hintValues.clear();
        HOLDER.remove();
    }
}
