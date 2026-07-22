package com.sharding.spi;

import com.sharding.exception.ShardingException;

import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.Properties;

/**
 * SPI 注册表 — 类型名到实现类的映射 + 实例化
 *
 * <p>系统内置一个 Map&lt;String, Class&gt; 类型注册表，类型名映射到实现类。
 * 配置加载时先查注册表，找到则实例化；找不到则当作全限定类名用反射加载。
 * 实例化后统一调用 init(props) 注入属性。</p>
 *
 * @author spec
 * @since 2026-07-21
 */
public final class TypedSPIRegistry {

    private static final Map<Class<?>, Map<String, Class<?>>> REGISTRY = new HashMap<>();

    static {
        // 注册内置分片算法
        register(PreciseShardingAlgorithm.class, "MOD",
                "com.sharding.spi.builtin.ModShardingAlgorithm");
        register(PreciseShardingAlgorithm.class, "HASH_MOD",
                "com.sharding.spi.builtin.HashModShardingAlgorithm");
        register(PreciseShardingAlgorithm.class, "INLINE",
                "com.sharding.spi.builtin.InlineShardingAlgorithm");
        // 注册内置主键生成器
        register(KeyGenerator.class, "SNOWFLAKE",
                "com.sharding.spi.builtin.SnowflakeKeyGenerator");
    }

    private TypedSPIRegistry() {
    }

    /**
     * 注册类型名到实现类的映射
     *
     * @param spiClass  接口类型
     * @param typeName  类型名，如 "MOD"
     * @param implClass 实现类全限定名
     */
    public static void register(Class<?> spiClass, String typeName, String implClass) {
        REGISTRY.computeIfAbsent(spiClass, k -> new HashMap<>()).put(typeName, null);
        // 延迟加载：先存全限定名，首次使用时才 Class.forName
        REGISTRY.get(spiClass).put(typeName, loadClass(implClass));
    }

    /**
     * 加载算法/生成器实例
     *
     * @param spiClass   接口类型
     * @param typeOrName 类型名（查注册表）或全限定类名（反射加载）
     * @param props      属性，实例化后通过 init() 注入
     * @return 已 init 的实例
     */
    @SuppressWarnings("unchecked")
    public static <T extends TypedSPI> T newInstance(
            Class<T> spiClass, String typeOrName, Properties props) {
        if (typeOrName == null || typeOrName.trim().isEmpty()) {
            throw new ShardingException("SPI 类型名不能为空");
        }

        // 先查注册表
        Class<?> implClass = REGISTRY
                .getOrDefault(spiClass, Collections.emptyMap())
                .get(typeOrName);

        if (implClass == null) {
            // 不是内置类型名，尝试当全限定类名反射加载
            implClass = loadClass(typeOrName);
        }

        try {
            T instance = (T) implClass.getDeclaredConstructor().newInstance();
            instance.init(props);
            return instance;
        } catch (Exception e) {
            throw new ShardingException("无法实例化 SPI 实现: " + typeOrName, e);
        }
    }

    private static Class<?> loadClass(String className) {
        try {
            return Class.forName(className);
        } catch (ClassNotFoundException e) {
            throw new ShardingException("无法加载类: " + className, e);
        }
    }
}
