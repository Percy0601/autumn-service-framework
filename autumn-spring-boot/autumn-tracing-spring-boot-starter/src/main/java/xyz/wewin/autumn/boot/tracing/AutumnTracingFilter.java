package xyz.wewin.autumn.boot.tracing;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;

import org.apache.thrift.TException;

import io.opentelemetry.api.OpenTelemetry;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanContext;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.api.trace.Tracer;
import io.opentelemetry.api.trace.propagation.W3CTraceContextPropagator;
import io.opentelemetry.context.Context;
import io.opentelemetry.context.Scope;
import io.opentelemetry.context.propagation.TextMapGetter;
import io.opentelemetry.context.propagation.TextMapPropagator;

import xyz.wewin.autumn.api.extension.Activate;
import xyz.wewin.autumn.api.extension.AutumnFilter;
import xyz.wewin.autumn.api.extension.AutumnFilterChain;
import xyz.wewin.autumn.api.extension.AutumnInvocation;
import xyz.wewin.autumn.api.extension.AutumnInvoker;

/**
 * OpenTelemetry 追踪过滤器参考实现（独立 starter，默认不启用）。
 *
 * <ul>
 *   <li>消费端（CLIENT span）：以当前 {@code Context.current()} 为父，创建 span 后把 W3C
 *       {@code traceparent}/{@code tracestate} 注入 invocation attachments 随 field-0 出站；</li>
 *   <li>服务端（SERVER span）：从 invocation attachments 提取 {@code traceparent} 恢复上游上下文，
 *       把服务端 span 设为当前上下文后再执行业务，业务内的下游 RPC 自动继承同一链路；</li>
 *   <li>同时把当前 span 的 {@code traceId}/{@code spanId} 写入 attachments，与日志关联字段保持一致，
 *       避免 {@code AttachableBinaryProtocol} 在缺失时退回随机 UUID；</li>
 *   <li>异常时 {@code recordException} 并标记 {@link StatusCode#ERROR}；span 在 finally 中结束并恢复上下文。</li>
 * </ul>
 *
 * <p>由 {@code autumn-tracing-spring-boot-starter} 的条件装配注册，需显式配置
 * {@code autumn.tracing.enabled=true} 才生效（默认 false）。容器中有 {@code OpenTelemetry} Bean
 * （如 OpenTelemetry Spring Boot starter）时使用该 Bean，否则退回 {@code GlobalOpenTelemetry.get()}
 * （javaagent 模式）；两者都没有时 tracer 为 noop，过滤器为空操作。</p>
 *
 * @author baoxin.zhao
 * @date 2026/12/23
 */
@Activate(group = {AutumnFilterChain.PROVIDER, AutumnFilterChain.CONSUMER}, order = Integer.MIN_VALUE + 1)
public class AutumnTracingFilter implements AutumnFilter {

    /** W3C trace context 头，经 field-0 attachment 跨进程透传 */
    public static final String TRACE_PARENT = "traceparent";
    public static final String TRACE_STATE = "tracestate";
    /** 日志关联字段，与 AttachableBinaryProtocol 约定一致 */
    public static final String TRACE_ID = "traceId";
    public static final String SPAN_ID = "spanId";

    private static final String INSTRUMENTATION_NAME = "xyz.wewin.autumn";
    private static final TextMapPropagator PROPAGATOR = W3CTraceContextPropagator.getInstance();

    private static final TextMapGetter<Map<String, String>> GETTER = (carrier, key) -> {
        if (carrier == null || key == null) {
            return null;
        }
        String value = carrier.get(key);
        if (value != null) {
            return value;
        }
        // W3C 头按规范是小写，这里兼容大小写不同的 attachment key
        for (Map.Entry<String, String> entry : carrier.entrySet()) {
            if (key.equalsIgnoreCase(entry.getKey())) {
                return entry.getValue();
            }
        }
        return null;
    };

    private final Tracer tracer;

    public AutumnTracingFilter(OpenTelemetry openTelemetry) {
        this(Objects.requireNonNull(openTelemetry, "openTelemetry")
                .getTracer(INSTRUMENTATION_NAME));
    }

    public AutumnTracingFilter(Tracer tracer) {
        this.tracer = Objects.requireNonNull(tracer, "tracer");
    }

    @Override
    public String name() {
        return "autumn-tracing";
    }

    @Override
    public Object invoke(AutumnInvoker next, AutumnInvocation invocation) throws TException {
        boolean consumer = AutumnFilterChain.CONSUMER.equalsIgnoreCase(invocation.getSide());
        String service = orEmpty(invocation.getService());
        String method = orEmpty(invocation.getMethodName());

        Context parent = consumer ? Context.current() : extract(invocation.getAttachments());
        Span span = tracer.spanBuilder(service + '/' + method)
                .setParent(parent)
                .setSpanKind(consumer ? SpanKind.CLIENT : SpanKind.SERVER)
                .setAttribute("rpc.system", "thrift")
                .setAttribute("rpc.service", service)
                .setAttribute("rpc.method", method)
                .startSpan();
        Context context = parent.with(span);

        if (consumer) {
            inject(context, invocation);
        }
        SpanContext spanContext = span.getSpanContext();
        if (spanContext.isValid()) {
            invocation.setAttachment(TRACE_ID, spanContext.getTraceId());
            invocation.setAttachment(SPAN_ID, spanContext.getSpanId());
        }

        try (Scope ignored = context.makeCurrent()) {
            return next.invoke(invocation);
        } catch (TException | RuntimeException | Error e) {
            span.recordException(e);
            span.setStatus(StatusCode.ERROR, e.getMessage() == null ? e.getClass().getName() : e.getMessage());
            throw e;
        } finally {
            span.end();
        }
    }

    private static Context extract(Map<String, String> attachments) {
        if (attachments == null || attachments.isEmpty()) {
            return Context.current();
        }
        return PROPAGATOR.extract(Context.current(), attachments, GETTER);
    }

    private static void inject(Context context, AutumnInvocation invocation) {
        Map<String, String> carrier = new HashMap<>();
        PROPAGATOR.inject(context, carrier, (map, key, value) -> {
            if (key != null && value != null) {
                map.put(key, value);
            }
        });
        carrier.forEach(invocation::setAttachment);
    }

    private static String orEmpty(String value) {
        return value == null ? "" : value;
    }
}