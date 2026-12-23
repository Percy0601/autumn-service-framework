package xyz.wewin.autumn.boot.observability;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicReference;

import org.apache.thrift.TException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import io.opentelemetry.api.OpenTelemetry;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanContext;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.sdk.OpenTelemetrySdk;
import io.opentelemetry.sdk.common.CompletableResultCode;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.data.SpanData;
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor;
import io.opentelemetry.sdk.trace.export.SpanExporter;

import xyz.wewin.autumn.api.extension.AutumnFilterChain;
import xyz.wewin.autumn.api.extension.AutumnInvocation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * OpenTelemetry 追踪过滤器参考实现：CLIENT/SERVER span、W3C traceparent 透传、异常状态与上下文恢复。
 */
class AutumnTracingFilterTest {

    private static final String SERVICE = "com.sample.Service$Iface";

    private CollectingExporter exporter;
    private SdkTracerProvider tracerProvider;
    private AutumnTracingFilter filter;

    @BeforeEach
    void setUp() {
        exporter = new CollectingExporter();
        tracerProvider = SdkTracerProvider.builder()
                .addSpanProcessor(SimpleSpanProcessor.create(exporter))
                .build();
        OpenTelemetry openTelemetry = OpenTelemetrySdk.builder()
                .setTracerProvider(tracerProvider)
                .build();
        filter = new AutumnTracingFilter(openTelemetry);
    }

    @AfterEach
    void tearDown() {
        tracerProvider.close();
    }

    @Test
    void consumerCreatesClientSpanAndInjectsTraceContextIntoAttachments() throws Exception {
        AutumnInvocation invocation = new AutumnInvocation(AutumnFilterChain.CONSUMER, "demo-app", SERVICE, "echo",
                new Class<?>[]{String.class}, new Object[]{"hi"}, Map.of("tenant", "acme"));

        Object result = filter.invoke(inv -> "ok", invocation);

        assertEquals("ok", result);
        assertEquals(1, exporter.spans.size());
        SpanData span = exporter.spans.get(0);
        assertEquals(SpanKind.CLIENT, span.getKind());
        assertEquals(SERVICE + "/echo", span.getName());
        assertEquals("thrift", span.getAttributes().get(AttributeKey.stringKey("rpc.system")));
        assertEquals(SERVICE, span.getAttributes().get(AttributeKey.stringKey("rpc.service")));
        assertEquals("echo", span.getAttributes().get(AttributeKey.stringKey("rpc.method")));

        // traceparent 注入 attachments（W3C 格式：00-<traceId>-<spanId>-<flags>）
        String traceparent = invocation.getAttachment("traceparent");
        assertNotNull(traceparent);
        assertTrue(traceparent.startsWith("00-" + span.getTraceId() + "-" + span.getSpanId() + "-"),
                traceparent);
        // 日志关联 ID 与当前 span 对齐；原有 attachment 保留
        assertEquals(span.getTraceId(), invocation.getAttachment("traceId"));
        assertEquals(span.getSpanId(), invocation.getAttachment("spanId"));
        assertEquals("acme", invocation.getAttachment("tenant"));
        // 调用结束后当前上下文恢复
        assertFalse(Span.current().getSpanContext().isValid());
    }

    @Test
    void providerExtractsTraceparentAsParentAndMakesServerSpanCurrent() throws Exception {
        String parentTraceId = "4bf92f3577b34da6a3ce929d0e0e4736";
        String parentSpanId = "00f067aa0ba902b7";
        String traceparent = "00-" + parentTraceId + "-" + parentSpanId + "-01";
        AutumnInvocation invocation = new AutumnInvocation(AutumnFilterChain.PROVIDER, null, SERVICE, "echo",
                new Class<?>[]{String.class}, new Object[]{"hi"}, Map.of("traceparent", traceparent));

        AtomicReference<SpanContext> businessSpan = new AtomicReference<>();
        Object result = filter.invoke(inv -> {
            businessSpan.set(Span.current().getSpanContext());
            return "ok";
        }, invocation);

        assertEquals("ok", result);
        assertEquals(1, exporter.spans.size());
        SpanData span = exporter.spans.get(0);
        assertEquals(SpanKind.SERVER, span.getKind());
        assertEquals(parentTraceId, span.getTraceId());
        assertEquals(parentSpanId, span.getParentSpanId());

        assertTrue(businessSpan.get().isValid());
        assertEquals(parentTraceId, businessSpan.get().getTraceId());
        assertEquals(span.getSpanId(), businessSpan.get().getSpanId());
        // 服务端 span ID 写入 attachments，业务可从 AttachmentContext 读到当前 span
        assertEquals(parentTraceId, invocation.getAttachment("traceId"));
        assertEquals(span.getSpanId(), invocation.getAttachment("spanId"));
        assertFalse(Span.current().getSpanContext().isValid());
    }

    @Test
    void exceptionIsRecordedAndSpanMarkedError() {
        AutumnInvocation invocation = new AutumnInvocation(AutumnFilterChain.PROVIDER, null, SERVICE, "echo",
                new Class<?>[]{String.class}, new Object[]{"hi"}, Map.of());
        TException failure = new TException("boom");

        TException thrown = assertThrows(TException.class,
                () -> filter.invoke(inv -> { throw failure; }, invocation));

        assertSame(failure, thrown);
        assertEquals(1, exporter.spans.size());
        SpanData span = exporter.spans.get(0);
        assertEquals(StatusCode.ERROR, span.getStatus().getStatusCode());
        assertFalse(span.getEvents().isEmpty(), "exception event should be recorded");
    }

    @Test
    void providerWithoutTraceparentStillCreatesNewTrace() throws Exception {
        AutumnInvocation invocation = new AutumnInvocation(AutumnFilterChain.PROVIDER, null, SERVICE, "echo",
                new Class<?>[]{}, new Object[]{}, Map.of("tenant", "acme"));

        filter.invoke(inv -> "ok", invocation);

        SpanData span = exporter.spans.get(0);
        assertTrue(!span.getTraceId().isEmpty());
        assertFalse(span.getParentSpanContext().isValid(), "no upstream traceparent means a root span");
        assertEquals(span.getTraceId(), invocation.getAttachment("traceId"));
    }

    /** 收集导出 span 的测试用 SpanExporter。 */
    private static final class CollectingExporter implements SpanExporter {

        private final List<SpanData> spans = new CopyOnWriteArrayList<>();

        @Override
        public CompletableResultCode export(Collection<SpanData> batch) {
            spans.addAll(batch);
            return CompletableResultCode.ofSuccess();
        }

        @Override
        public CompletableResultCode flush() {
            return CompletableResultCode.ofSuccess();
        }

        @Override
        public CompletableResultCode shutdown() {
            return CompletableResultCode.ofSuccess();
        }
    }
}