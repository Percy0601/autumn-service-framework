package xyz.wewin.autumn.boot.observability;

import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

import org.apache.thrift.TApplicationException;
import org.apache.thrift.TException;
import org.apache.thrift.transport.TTransportException;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;

import xyz.wewin.autumn.api.extension.Activate;
import xyz.wewin.autumn.api.extension.AutumnFilter;
import xyz.wewin.autumn.api.extension.AutumnFilterChain;
import xyz.wewin.autumn.api.extension.AutumnInvocation;
import xyz.wewin.autumn.api.extension.AutumnInvoker;

/**
 * Micrometer 指标过滤器（可选依赖，非强制）。
 *
 * <p>处于消费端/服务端过滤器链最外层，记录每次 RPC 的耗时与结果分类：</p>
 * <ul>
 *   <li>指标名：{@code autumn.rpc.duration}（{@link Timer}，同时提供次数、总耗时、最大值）</li>
 *   <li>标签：{@code side}(provider/consumer)、{@code service}(thrift 接口全限定名)、
 *       {@code method}、{@code outcome}（success / application_error / transport_error /
 *       service_error / error），保持低基数，不打实例 IP / traceId 等</li>
 * </ul>
 *
 * <p>仅在 classpath 存在 {@code micrometer-core} 且容器中有 {@code MeterRegistry} 时由
 * {@code AutumnAutoConfig} 条件装配；关闭开关：{@code autumn.metrics.enabled=false}。</p>
 *
 * @author baoxin.zhao
 * @date 2026/12/23
 */
@Activate(group = {AutumnFilterChain.PROVIDER, AutumnFilterChain.CONSUMER}, order = Integer.MIN_VALUE)
public class AutumnMetricsFilter implements AutumnFilter {

    /** 指标名 */
    public static final String METRIC_DURATION = "autumn.rpc.duration";

    public static final String OUTCOME_SUCCESS = "success";
    /** 服务端 TApplicationException（未知方法/协议错误等） */
    public static final String OUTCOME_APPLICATION_ERROR = "application_error";
    /** 传输层异常（建连失败/超时/连接断开） */
    public static final String OUTCOME_TRANSPORT_ERROR = "transport_error";
    /** 其它 TException（IDL 声明的业务异常、协议/编解码异常） */
    public static final String OUTCOME_SERVICE_ERROR = "service_error";
    /** 运行时异常/错误 */
    public static final String OUTCOME_ERROR = "error";

    private final MeterRegistry registry;
    /** Timer 按 side|service|method|outcome 缓存，避免每次调用重复构建 meter id */
    private final Map<String, Timer> timers = new ConcurrentHashMap<>();

    public AutumnMetricsFilter(MeterRegistry registry) {
        this.registry = Objects.requireNonNull(registry, "registry");
    }

    public MeterRegistry getRegistry() {
        return registry;
    }

    @Override
    public String name() {
        return "autumn-metrics";
    }

    @Override
    public Object invoke(AutumnInvoker next, AutumnInvocation invocation) throws TException {
        long start = System.nanoTime();
        String outcome = OUTCOME_SUCCESS;
        try {
            return next.invoke(invocation);
        } catch (TApplicationException e) {
            outcome = OUTCOME_APPLICATION_ERROR;
            throw e;
        } catch (TTransportException e) {
            outcome = OUTCOME_TRANSPORT_ERROR;
            throw e;
        } catch (TException e) {
            outcome = OUTCOME_SERVICE_ERROR;
            throw e;
        } catch (RuntimeException | Error e) {
            outcome = OUTCOME_ERROR;
            throw e;
        } finally {
            timer(invocation, outcome).record(System.nanoTime() - start, TimeUnit.NANOSECONDS);
        }
    }

    private Timer timer(AutumnInvocation invocation, String outcome) {
        String side = orUnknown(invocation.getSide());
        String service = orUnknown(invocation.getService());
        String method = orUnknown(invocation.getMethodName());
        String key = side + '|' + service + '|' + method + '|' + outcome;
        return timers.computeIfAbsent(key, ignored -> Timer.builder(METRIC_DURATION)
                .description("Duration of Autumn RPC invocations")
                .tag("side", side)
                .tag("service", service)
                .tag("method", method)
                .tag("outcome", outcome)
                .register(registry));
    }

    private static String orUnknown(String value) {
        return value == null || value.isEmpty() ? "unknown" : value;
    }
}