---
id: "010"
title: "ShardingAlgorithm 与 KeyGenerator 可插拔扩展机制"
type: grilling
status: closed
claimed_by: agent
blocked_by: []
labels: [wayfinder:grilling]
---

## Question

用户如何提供自定义的分片算法和主键生成器实现？系统如何发现和实例化？

#003 已确定三种分片算法接口（PreciseShardingAlgorithm / RangeShardingAlgorithm / HintShardingAlgorithm）。#005 已确定 KeyGenerator 接口（`Comparable<?> generateKey()`）。两者是同一设计模式——可插拔扩展。本 ticket 统一决定两者的扩展机制。

需要决策的设计问题：

1. **加载方式**：
   - **Java SPI（ServiceLoader）**：实现声明在 `META-INF/services/` 中，系统通过 ServiceLoader 自动发现。解耦好，但调试不直观。
   - **配置指定类名 + 反射实例化**：配置文件中写类的全限定名，系统用反射创建实例。简单直接，ShardingSphere 采用这种方式。
   - **用户直接提供实例**：Java API 配置时用户 new 出实例传进去。最简单，但 YAML 配置不支持。
   - **混合**：YAML 配置用类名 + 反射，Java API 用直接提供实例。
2. **属性注入**：某些算法/生成器需要配置参数（如取模算法的模数、Snowflake 的 worker-id）。属性如何注入到实例？构造器参数 / setter / 注解？
3. **内置实现**：系统是否提供常用内置实现（如取模 `MOD`、哈希 `HASH_MOD`、行表达式 `INLINE` 算法；`SNOWFLAKE` 生成器）？用户直接用名字引用还是也要自己实现？

### 上下文

- #003 已定义三种分片算法接口
- #005 已定义 KeyGenerator 接口（`Comparable<?> generateKey()`），选定 Snowflake 算法
- 以理解原理为主
- 配置模型（#006）会涉及配置格式，本 ticket 决定实例的加载机制

## Resolution

### 决策

1. **混合加载方式**：YAML 配置用类名 + 反射实例化（或类型名查内置注册表，见下），Java API 配置时用户直接 `new` 出实例传进去。两种场景各取最简方式。
2. **属性注入用 setter + Properties**：算法/生成器接口扩展一个 `init(Properties props)` 方法，系统实例化后调用 `init()` 注入属性。算法内部从 `props` 取值。
3. **提供内置实现**：系统内置一个 `Map<String, Class>` 类型注册表，类型名映射到实现类。提供 MOD / HASH_MOD / INLINE / SNOWFLAKE 内置实现，用户用类型名引用。

### 设计细节

#### 接口契约

算法和生成器接口统一继承自一个 `TypedSPI` 接口，承载类型注册和属性注入能力：

```java
public interface TypedSPI {
    /**
     * 内置实现的类型名，如 "MOD"、"SNOWFLAKE"。
     * 自定义实现返回 null——这类实现只能通过全限定类名或直接传实例使用。
     */
    String getType();

    /**
     * 系统在实例化后调用，注入配置中的 props。
     * 默认空实现，子类按需覆写。
     */
    default void init(Properties props) {}
}

public interface PreciseShardingAlgorithm<T extends Comparable<?>> extends TypedSPI {
    String doSharding(Collection<String> availableTargets, PreciseShardingValue<T> shardingValue);
}

public interface KeyGenerator extends TypedSPI {
    Comparable<?> generateKey();
}
```

#### 类型注册表

```java
public final class TypedSPIRegistry {
    private static final Map<Class<?>, Map<String, Class<?>>> REGISTRY = new HashMap<>();

    static {
        register(PreciseShardingAlgorithm.class, "MOD", ModShardingAlgorithm.class);
        register(PreciseShardingAlgorithm.class, "HASH_MOD", HashModShardingAlgorithm.class);
        register(PreciseShardingAlgorithm.class, "INLINE", InlineShardingAlgorithm.class);
        register(KeyGenerator.class, "SNOWFLAKE", SnowflakeKeyGenerator.class);
    }

    /**
     * 加载算法实例。
     * @param spiClass   接口类型
     * @param typeOrName 类型名（查注册表）或全限定类名（反射加载）
     * @param props      属性，实例化后通过 init() 注入
     * @return 已 init 的实例
     */
    @SuppressWarnings("unchecked")
    public static <T extends TypedSPI> T newInstance(
            Class<T> spiClass, String typeOrName, Properties props) {
        Class<?> implClass = REGISTRY
                .getOrDefault(spiClass, Collections.emptyMap())
                .get(typeOrName);
        if (implClass == null) {
            // 不是内置类型名，尝试当全限定类名反射加载
            implClass = Class.forName(typeOrName);
        }
        T instance = (T) implClass.getDeclaredConstructor().newInstance();
        instance.init(props);
        return instance;
    }
}
```

#### 配置加载流程

```
YAML 配置加载                          Java API 配置
    │                                      │
    ▼                                      ▼
读到 typeOrName + props                用户直接 new 实例
    │                                      │  （用户自行调 init 或构造时传参）
    ▼                                      │
TypedSPIRegistry.newInstance(...)      │
  ├─ 查注册表，命中内置类型？           │
  │    是 → 反射 new 实例               │
  │    否 → Class.forName + 反射 new    │
  └─ instance.init(props)              │
    │                                      │
    ▼                                      ▼
得到已初始化的算法/生成器实例 ←───────────┘
```

#### 内置实现示例

```java
// 取模分片算法
public class ModShardingAlgorithm implements PreciseShardingAlgorithm<Long> {
    private int shardingCount;

    @Override
    public String getType() { return "MOD"; }

    @Override
    public void init(Properties props) {
        shardingCount = Integer.parseInt(props.getProperty("sharding-count"));
    }

    @Override
    public String doSharding(Collection<String> availableTargets,
                             PreciseShardingValue<Long> shardingValue) {
        long value = shardingValue.getValue();
        int index = (int) (value % shardingCount);
        return new ArrayList<>(availableTargets).get(index);
    }
}

// Snowflake 主键生成器
public class SnowflakeKeyGenerator implements KeyGenerator {
    private long workerId;

    @Override
    public String getType() { return "SNOWFLAKE"; }

    @Override
    public void init(Properties props) {
        workerId = Long.parseLong(props.getProperty("worker-id"));
    }

    @Override
    public Comparable<?> generateKey() {
        // Snowflake 算法实现（#005 已定）
        return nextId();
    }
}
```

#### 配置示例

```yaml
# YAML 配置：用类型名 + props
tables:
  t_order:
    actualDataNodes: ds_${0..1}.t_order_${0..3}
    databaseStrategy:
      standard:
        shardingColumn: user_id
        preciseAlgorithm: MOD              # 类型名
        props: {sharding-count: 2}
    keyGenerator:
      column: order_id
      type: SNOWFLAKE                     # 类型名
      props: {worker-id: 0}
```

```java
// Java API 配置：直接传实例
ShardingRule rule = ShardingRule.builder()
    .tableRule(TableRule.builder("t_order")
        .actualDataNodes("ds_${0..1}.t_order_${0..3}")
        .databaseStrategy(new StandardStrategy(
            "user_id",
            new MyModShardingAlgorithm(2),  // 用户 new 实例直接传
            null))
        .keyGenerator(new MyKeyGenerator()) // 用户 new 实例直接传
        .build())
    .build();
```

### 设计论证

- **混合加载**的理由：YAML 是声明式配置，天然适合字符串形式的类型名/类名；Java API 是编程式配置，直接传实例最自然且类型安全。两种方式各自最优，强制统一反而别扭。
- **init(Properties)**的理由：与 Java Bean 约定一致，反射实例化只需无参构造器（简单），属性注入是独立的、可选的步骤（灵活）。比构造器参数更易反射，比注解扫描更简单。
- **类型注册表**的理由：用户用 `MOD` 比写 `com.example.ModShardingAlgorithm` 简洁得多，且内置实现即开即用。注册表查不到时回退到类名反射，兼顾内置便利和自定义扩展。
- **TypedSPI 统一接口**的理由：分片算法和主键生成器都是可插拔扩展，共享相同的加载和注入机制，统一接口避免重复设计。

### 不纳入

- **SPI（ServiceLoader）加载**：虽然 Java 标准方式，但配置不直观（要操作 META-INF/services 文件），且一个类无法用不同参数创建多个实例。配置指定类名 + 类型注册表已足够覆盖需求。
- **注解扫描属性注入**：优雅但实现复杂，对理解原理无增益。
- **Spring 集成**：作为纯 JDBC 中间件，不依赖 Spring。配置加载完成在 Bean 生命周期之外。

### 流水线位置

本决策影响配置加载阶段（#006 配置模型），在流水线启动前完成算法/生成器实例的创建和初始化。流水线本身（parse→generateKey→route→rewrite→execute→merge）不感知加载方式，只通过接口调用已初始化的实例。
