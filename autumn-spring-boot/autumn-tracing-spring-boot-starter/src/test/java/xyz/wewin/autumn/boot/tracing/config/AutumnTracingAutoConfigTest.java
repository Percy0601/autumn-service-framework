package xyz.wewin.autumn.boot.tracing.config;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.FilteredClassLoader;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import io.opentelemetry.api.OpenTelemetry;
import io.opentelemetry.sdk.OpenTelemetrySdk;
import io.opentelemetry.sdk.common.CompletableResultCode;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.data.SpanData;
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor;
import io.opentelemetry.sdk.trace.export.SpanExporter;

import xyz.wewin.autumn.api.extension.AutumnFilterChain;
import xyz.wewin.autumn.api.extension.AutumnInvocation;
import xyz.wewin.autumn.boot.tracing.AutumnTracingFilter;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * OpenTelemetry 追踪 starter 的条件装配测试：默认关闭，必须显式配置 autumn.tracing.enabled=true。
 */
class AutumnTracingAutoConfigTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(AutumnTracingAutoConfig.class));

    @Test
    void skippedWhenOtelApiAbsent() {
        runner.withClassLoader(new FilteredClassLoader("io.opentelemetry"))
                .withPropertyValues("autumn.tracing.enabled=true")
                .run(context -> assertTrue(context.getBeansOfType(AutumnTracingFilter.class).isEmpty()));
    }

    @Test
    void disabledByDefaultEvenWhenOtelApiPresent() {
        runner.run(context -> assertTrue(context.getBeansOfType(AutumnTracingFilter.class).isEmpty()));
    }

    @Test
    void disabledWhenPropertyFalse() {
        runner.withPropertyValues("autumn.tracing.enabled=false")
                .run(context -> assertTrue(context.getBeansOfType(AutumnTracingFilter.class).isEmpty()));
    }

    @Test
    void registeredWithGlobalFallbackWhenEnabledAndNoBeanPresent() {
        runner.withPropertyValues("autumn.tracing.enabled=true")
                .run(context -> assertEquals(1, context.getBeansOfType(AutumnTracingFilter.class).size()));
    }

    @Test
    void registeredWhenEnabledAndUsesContainerOpenTelemetryBean() throws Exception {
        List<SpanData> exported = new CopyOnWriteArrayList<>();
        SdkTracerProvider tracerProvider = SdkTracerProvider.builder()
                .addSpanProcessor(SimpleSpanProcessor.create(new SpanExporter() {
                    @Override
                    public CompletableResultCode export(Collection<SpanData> batch) {
                        exported.addAll(batch);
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
                }))
                .build();
        OpenTelemetry openTelemetry = OpenTelemetrySdk.builder()
                .setTracerProvider(tracerProvider)
                .build();
        try {
            runner.withBean(OpenTelemetry.class, () -> openTelemetry)
                    .withPropertyValues("autumn.tracing.enabled=true")
                    .run(context -> {
                        assertEquals(1, context.getBeansOfType(AutumnTracingFilter.class).size());
                        AutumnTracingFilter filter = context.getBean("autumnTracingFilter", AutumnTracingFilter.class);
                        AutumnInvocation invocation = new AutumnInvocation(AutumnFilterChain.CONSUMER, "demo-app",
                                "com.sample.Service$Iface", "echo",
                                new Class<?>[]{String.class}, new Object[]{"hi"}, Map.of());
                        filter.invoke(inv -> "ok", invocation);
                        assertEquals(1, exported.size());
                        assertEquals("com.sample.Service$Iface/echo", exported.get(0).getName());
                        assertNotNull(invocation.getAttachment("traceparent"));
                    });
        } finally {
            tracerProvider.close();
        }
    }
}