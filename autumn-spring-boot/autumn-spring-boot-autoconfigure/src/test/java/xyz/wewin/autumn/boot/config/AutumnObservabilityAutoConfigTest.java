package xyz.wewin.autumn.boot.config;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.FilteredClassLoader;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.opentelemetry.api.OpenTelemetry;
import io.opentelemetry.sdk.OpenTelemetrySdk;
import io.opentelemetry.sdk.common.CompletableResultCode;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.data.SpanData;
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor;
import io.opentelemetry.sdk.trace.export.SpanExporter;

import xyz.wewin.autumn.api.extension.AutumnFilterChain;
import xyz.wewin.autumn.api.extension.AutumnInvocation;
import xyz.wewin.autumn.boot.observability.AutumnMetricsFilter;
import xyz.wewin.autumn.boot.observability.AutumnTracingFilter;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 可观测性条件装配测试：仅测试嵌套的可观测性配置类，不启动 AutumnLifecycle / provider。
 */
class AutumnObservabilityAutoConfigTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(
                    AutumnAutoConfig.MetricsConfiguration.class,
                    AutumnAutoConfig.TracingConfiguration.class));

    @Test
    void filtersSkippedWhenObservabilityLibrariesAbsent() {
        runner.withClassLoader(new FilteredClassLoader("io.micrometer", "io.opentelemetry"))
                .run(context -> {
                    assertTrue(context.getBeansOfType(AutumnMetricsFilter.class).isEmpty());
                    assertTrue(context.getBeansOfType(AutumnTracingFilter.class).isEmpty());
                });
    }

    @Test
    void metricsFilterRegisteredWhenMeterRegistryPresent() {
        runner.withBean(MeterRegistry.class, SimpleMeterRegistry::new)
                .run(context -> {
                    assertEquals(1, context.getBeansOfType(AutumnMetricsFilter.class).size());
                    AutumnMetricsFilter filter = context.getBean("autumnMetricsFilter", AutumnMetricsFilter.class);
                    assertNotNull(filter.getRegistry());
                    assertEquals(1, context.getBeansOfType(MeterRegistry.class).size());
                });
    }

    @Test
    void metricsFilterSkippedWhenNoMeterRegistryBean() {
        runner.run(context -> assertTrue(context.getBeansOfType(AutumnMetricsFilter.class).isEmpty()));
    }

    @Test
    void metricsFilterDisabledByProperty() {
        runner.withBean(MeterRegistry.class, SimpleMeterRegistry::new)
                .withPropertyValues("autumn.metrics.enabled=false")
                .run(context -> assertTrue(context.getBeansOfType(AutumnMetricsFilter.class).isEmpty()));
    }

    @Test
    void metricsBindingsExistInAutumnProperties() {
        AutumnProperties properties = new AutumnProperties();
        assertEquals(Boolean.TRUE, properties.getMetrics().getEnabled());
        assertEquals(Boolean.TRUE, properties.getTracing().getEnabled());
    }

    @Test
    void tracingFilterRegisteredWhenOtelApiPresentAndUsesContainerBean() throws Exception {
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

    @Test
    void tracingFilterRegisteredWithGlobalFallbackWhenNoBeanPresent() {
        runner.run(context -> assertEquals(1, context.getBeansOfType(AutumnTracingFilter.class).size()));
    }

    @Test
    void tracingFilterDisabledByProperty() {
        runner.withPropertyValues("autumn.tracing.enabled=false")
                .run(context -> assertTrue(context.getBeansOfType(AutumnTracingFilter.class).isEmpty()));
    }
}