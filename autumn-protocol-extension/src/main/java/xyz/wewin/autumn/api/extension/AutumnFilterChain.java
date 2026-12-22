package xyz.wewin.autumn.api.extension;

import org.apache.thrift.TException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import xyz.wewin.autumn.api.util.AutumnException;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.ServiceConfigurationError;
import java.util.ServiceLoader;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Supplier;

/**
 * Autumn 过滤器链（参考 Dubbo Filter 链，同步调用简化版）。
 *
 * <p>过滤器来源（同类以编程式注册优先）：</p>
 * <ol>
 *   <li>SPI：{@code META-INF/services/xyz.wewin.autumn.api.extension.AutumnFilter}；</li>
 *   <li>编程式：{@link #register(AutumnFilter)}（Spring Bean 由 AutumnBeanPostProcessor 自动调用）。</li>
 * </ol>
 *
 * <p>分组与顺序由 {@link Activate} 声明，按 order 升序（同 order 按类全限定名升序）。
 * 链按 {@code side + service} 懒构建并缓存；注册新过滤器自动失效缓存。</p>
 *
 * <p>GraalVM native-image：生成代理/装配器直接以 lambda 调用 {@link #invokeConsumer} /
 * {@link #invokeProvider}，不依赖反射；SPI 仅需把 descriptor 与实现类构造器注册进 reachability metadata
 * （Spring AOT 下 {@code META-INF/services/.*} 已由 AutumnRuntimeHints 注册），或者直接把过滤器声明为 Spring Bean。</p>
 *
 * @author baoxin.zhao
 * @date 2026/12/22
 */
public final class AutumnFilterChain {

    /** 服务端（provider）侧过滤器链 */
    public static final String PROVIDER = "provider";
    /** 消费端（consumer）侧过滤器链 */
    public static final String CONSUMER = "consumer";

    private static final Logger log = LoggerFactory.getLogger(AutumnFilterChain.class);

    /** 编程式注册的过滤器 */
    private static final CopyOnWriteArrayList<Registration> REGISTRATIONS = new CopyOnWriteArrayList<>();
    /** key = side + ':' + service，首次调用时构建 */
    private static final ConcurrentHashMap<String, AutumnFilterChain> CHAINS = new ConcurrentHashMap<>();

    private final AutumnFilter[] filters;

    private AutumnFilterChain(AutumnFilter[] filters) {
        this.filters = filters;
    }

    /** 当前链中的过滤器，按实际执行顺序排列（诊断/测试用）。 */
    public List<AutumnFilter> getFilters() {
        return List.of(filters);
    }

    public boolean isEmpty() {
        return filters.length == 0;
    }

    /**
     * 获取某侧某服务的过滤器链，首次调用时从 SPI 与编程式注册构建并缓存。
     *
     * @param side    {@link #PROVIDER} 或 {@link #CONSUMER}
     * @param service thrift 接口全限定名
     */
    public static AutumnFilterChain of(String side, String service) {
        String normalizedSide = normalizeSide(side);
        String key = normalizedSide + ':' + (service == null ? "" : service);
        return CHAINS.computeIfAbsent(key, ignored -> build(normalizedSide));
    }

    /** 清空链缓存，下次调用按最新注册重新构建。 */
    public static void invalidate() {
        CHAINS.clear();
    }

    /**
     * 编程式注册一个过滤器，作用侧与 order 取自 {@link Activate}（无注解时两侧生效、order 0）。
     * 同类的 SPI 候选会被本次注册的实例覆盖。
     */
    public static void register(AutumnFilter filter) {
        if (filter == null) {
            return;
        }
        Activate activate = filter.getClass().getAnnotation(Activate.class);
        if (activate == null) {
            register(null, filter, 0);
            return;
        }
        Set<String> groups = normalizeGroups(activate.group());
        if (groups.isEmpty()) {
            register(null, filter, activate.order());
            return;
        }
        for (String group : groups) {
            register(group, filter, activate.order());
        }
    }

    /**
     * 编程式注册一个过滤器。
     *
     * @param side   {@link #PROVIDER} / {@link #CONSUMER}；null 表示两侧都生效
     * @param filter 过滤器实例（线程安全）
     * @param order  执行顺序，越小越先执行
     */
    public static void register(String side, AutumnFilter filter, int order) {
        if (filter == null) {
            throw new IllegalArgumentException("autumn filter must not be null");
        }
        String normalizedSide = side == null || side.isBlank() ? null : normalizeSide(side);
        REGISTRATIONS.add(new Registration(normalizedSide, filter, order));
        CHAINS.clear();
    }

    /** 清空编程式注册与链缓存（测试隔离或热重置用）。 */
    public static void reset() {
        REGISTRATIONS.clear();
        CHAINS.clear();
    }

    /**
     * 在链上执行一次调用。
     *
     * @param terminal   链尾的最终调用
     * @param invocation 调用上下文
     * @return 调用结果
     */
    public Object invoke(AutumnInvoker terminal, AutumnInvocation invocation) throws TException {
        AutumnInvoker invoker = terminal;
        for (int i = filters.length - 1; i >= 0; i--) {
            AutumnFilter filter = filters[i];
            AutumnInvoker next = invoker;
            invoker = current -> filter.invoke(next, current);
        }
        return invoker.invoke(invocation);
    }

    // ========================== 生成代理 / Spring 回退路径使用的调用入口 ==========================

    /**
     * 消费端调用入口：{@code _XxxProxy} 与 Spring {@code @Reference} 运行时回退代理使用。
     * 链尾执行 {@code call}（连接池借用 + thrift client 调用，使用 {@code invocation.getAttachments()} 出站）。
     *
     * @param refer          注册中心服务名（ReferenceConfig#name）
     * @param iface          thrift Iface 接口
     * @param method         方法名
     * @param parameterTypes 参数类型
     * @param arguments      调用参数
     * @param call           最终远程调用
     * @return 返回值（void 方法为 null）
     */
    public static <T> T invokeConsumer(String refer, Class<?> iface, String method,
                                       Class<?>[] parameterTypes, Object[] arguments,
                                       AutumnInvoker call) throws TException {
        String service = iface.getName();
        AutumnInvocation invocation = new AutumnInvocation(CONSUMER, refer, service, method,
                parameterTypes, arguments, AttachmentContext.snapshot());
        AutumnFilterChain chain = of(CONSUMER, service);
        if (chain.isEmpty()) {
            return cast(call.invoke(invocation));
        }
        return cast(chain.invoke(call, invocation));
    }

    /**
     * 服务端调用入口：{@code _XxxServiceRegister} 与 Spring 运行时回退包装使用。
     * 过滤器改写后的隐式参数会在业务实现执行前同步回 {@link AttachmentContext}。
     *
     * @param iface          thrift Iface 接口
     * @param method         方法名
     * @param parameterTypes 参数类型
     * @param arguments      调用参数
     * @param call           最终业务实现调用
     * @return 返回值（void 方法为 null）
     */
    public static <T> T invokeProvider(Class<?> iface, String method,
                                       Class<?>[] parameterTypes, Object[] arguments,
                                       AutumnInvoker call) throws TException {
        String service = iface.getName();
        AutumnInvocation invocation = new AutumnInvocation(PROVIDER, null, service, method,
                parameterTypes, arguments, AttachmentContext.snapshot());
        AutumnFilterChain chain = of(PROVIDER, service);
        if (chain.isEmpty()) {
            return cast(call.invoke(invocation));
        }
        AutumnInvoker terminal = current -> {
            // 过滤器可改写透传参数，业务实现与下游 RPC 读取到的是改写后的上下文
            AttachmentContext.replace(current.getAttachments());
            return call.invoke(current);
        };
        return cast(chain.invoke(terminal, invocation));
    }

    /**
     * 用 JDK 动态代理把业务实现包装成带过滤器链的 Iface，供没有生成装配器时的 Spring 回退路径使用。
     */
    public static Object wrapProvider(Class<?> iface, Object delegate) {
        InvocationHandler handler = (proxy, method, args) -> {
            if (method.getDeclaringClass() == Object.class) {
                return switch (method.getName()) {
                    case "equals" -> proxy == args[0];
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "toString" -> iface.getSimpleName() + "$autumnFilterProxy@"
                            + Integer.toHexString(System.identityHashCode(proxy));
                    default -> method.invoke(proxy, args);
                };
            }
            Object[] arguments = args == null ? new Object[0] : args;
            return invokeProvider(iface, method.getName(), method.getParameterTypes(), arguments, invocation -> {
                try {
                    return method.invoke(delegate, invocation.getArguments());
                } catch (InvocationTargetException e) {
                    throw rethrow(e.getCause());
                } catch (IllegalAccessException e) {
                    throw new AutumnException("autumn filter invoke provider fail, method:"
                            + iface.getName() + "#" + method.getName(), e);
                }
            });
        };
        return Proxy.newProxyInstance(iface.getClassLoader(), new Class<?>[]{iface}, handler);
    }

    // ========================== 内部实现 ==========================

    @SuppressWarnings("unchecked")
    private static <T> T cast(Object value) {
        return (T) value;
    }

    private static TException rethrow(Throwable cause) {
        if (cause instanceof TException te) {
            return te;
        }
        if (cause instanceof RuntimeException re) {
            throw re;
        }
        if (cause instanceof Error error) {
            throw error;
        }
        throw new AutumnException("autumn provider threw undeclared checked exception", cause);
    }

    private static AutumnFilterChain build(String side) {
        Map<String, Candidate> candidates = new LinkedHashMap<>();
        loadSpiCandidates(candidates);
        loadRegisteredCandidates(side, candidates);

        List<Candidate> ordered = new ArrayList<>(candidates.values());
        ordered.sort(Comparator.comparingInt((Candidate candidate) -> candidate.order)
                .thenComparing(candidate -> candidate.className));
        List<AutumnFilter> filters = new ArrayList<>(ordered.size());
        for (Candidate candidate : ordered) {
            if (!candidate.autoFor(side)) {
                continue;
            }
            AutumnFilter filter = candidate.get();
            if (filter != null) {
                filters.add(filter);
            }
        }
        if (!filters.isEmpty()) {
            log.info("autumn filter chain assembled, side:{}, filters:{}",
                    side, filters.stream().map(AutumnFilter::name).toList());
        }
        return new AutumnFilterChain(filters.toArray(new AutumnFilter[0]));
    }

    private static void loadSpiCandidates(Map<String, Candidate> candidates) {
        ServiceLoader<AutumnFilter> loader = ServiceLoader.load(AutumnFilter.class);
        try {
            Iterator<ServiceLoader.Provider<AutumnFilter>> iterator = loader.stream().iterator();
            while (iterator.hasNext()) {
                ServiceLoader.Provider<AutumnFilter> provider = iterator.next();
                Class<? extends AutumnFilter> type = provider.type();
                Activate activate = type.getAnnotation(Activate.class);
                candidates.put(type.getName(), new Candidate(type.getName(), type.getSimpleName(), provider::get,
                        activate == null ? Set.of() : normalizeGroups(activate.group()),
                        activate == null ? 0 : activate.order()));
            }
        } catch (ServiceConfigurationError e) {
            log.warn("autumn filter spi load fail: {}", e.toString());
        }
    }

    private static void loadRegisteredCandidates(String side, Map<String, Candidate> candidates) {
        Set<String> overridden = new HashSet<>();
        for (int i = 0; i < REGISTRATIONS.size(); i++) {
            Registration registration = REGISTRATIONS.get(i);
            if (registration.side != null && !registration.side.equals(side)) {
                continue;
            }
            AutumnFilter filter = registration.filter;
            Class<?> type = filter.getClass();
            // 编程式注册优先于同类的 SPI 候选；同一类的多次注册各自保留，不互相覆盖
            overridden.add(type.getName());
            String key = type.getName() + "#registration-" + i;
            candidates.put(key, new Candidate(type.getName(), type.getSimpleName(), () -> filter,
                    Set.of(side), registration.order));
        }
        for (String className : overridden) {
            candidates.remove(className);
        }
    }

    private static String normalizeSide(String side) {
        if (side == null) {
            throw new IllegalArgumentException("autumn filter side must not be null");
        }
        String value = side.trim().toLowerCase(Locale.ROOT);
        if (!PROVIDER.equals(value) && !CONSUMER.equals(value)) {
            throw new IllegalArgumentException("autumn filter side must be provider or consumer, value: " + side);
        }
        return value;
    }

    private static Set<String> normalizeGroups(String[] groups) {
        Set<String> result = new HashSet<>();
        if (groups == null) {
            return result;
        }
        for (String group : groups) {
            if (group != null && !group.isBlank()) {
                result.add(group.trim().toLowerCase(Locale.ROOT));
            }
        }
        return result;
    }

    private record Registration(String side, AutumnFilter filter, int order) {
    }

    private static final class Candidate {

        private final String className;
        private final String simpleName;
        private final Supplier<AutumnFilter> supplier;
        private final Set<String> groups;
        private final int order;
        private volatile AutumnFilter filter;
        private volatile boolean instantiated;

        private Candidate(String className, String simpleName, Supplier<AutumnFilter> supplier,
                          Set<String> groups, int order) {
            this.className = className;
            this.simpleName = simpleName;
            this.supplier = supplier;
            this.groups = groups;
            this.order = order;
        }

        /** SPI 候选按 @Activate 分组生效；编程式注册的候选 groups 固定为当前 side。 */
        private boolean autoFor(String side) {
            return groups.isEmpty() || groups.contains(side);
        }

        private AutumnFilter get() {
            if (!instantiated) {
                synchronized (this) {
                    if (!instantiated) {
                        AutumnFilter created = null;
                        try {
                            created = supplier.get();
                        } catch (Throwable t) {
                            log.warn("autumn filter instantiate fail, class:{}, error:{}, name:{}",
                                    className, t.toString(), simpleName);
                        }
                        filter = created;
                        instantiated = true;
                    }
                }
            }
            return filter;
        }
    }
}