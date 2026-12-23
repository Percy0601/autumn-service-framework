package xyz.wewin.autumn.boot.metrics.config;

import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.FilteredClassLoader;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;

import xyz.wewin.autumn.boot.metrics.AutumnMetricsFilter;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 指标 starter 条件装配测试：默认不启用，必须显式 autumn.metrics.enabled=true，
 * 且容器中存在 MeterRegistry Bean 才注册 Filter。
 */
class AutumnMetricsAutoConfigTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(AutumnMetricsAutoConfig.class));

    @Test
    void disabledByDefaultEvenWhenMeterRegistryPresent() {
        runner.withBean(MeterRegistry.class, SimpleMeterRegistry::new)
                .run(context -> assertTrue(context.getBeansOfType(AutumnMetricsFilter.class).isEmpty()));
    }

    @Test
    void registeredWhenEnabledAndMeterRegistryPresent() {
        runner.withBean(MeterRegistry.class, SimpleMeterRegistry::new)
                .withPropertyValues("autumn.metrics.enabled=true")
                .run(context -> {
                    assertEquals(1, context.getBeansOfType(AutumnMetricsFilter.class).size());
                    AutumnMetricsFilter filter = context.getBean("autumnMetricsFilter", AutumnMetricsFilter.class);
                    assertNotNull(filter.getRegistry());
                });
    }

    @Test
    void skippedWhenEnabledButNoMeterRegistryBean() {
        runner.withPropertyValues("autumn.metrics.enabled=true")
                .run(context -> assertTrue(context.getBeansOfType(AutumnMetricsFilter.class).isEmpty()));
    }

    @Test
    void disabledWhenPropertyFalse() {
        runner.withBean(MeterRegistry.class, SimpleMeterRegistry::new)
                .withPropertyValues("autumn.metrics.enabled=false")
                .run(context -> assertTrue(context.getBeansOfType(AutumnMetricsFilter.class).isEmpty()));
    }

    @Test
    void skippedWhenMicrometerClassAbsent() {
        runner.withClassLoader(new FilteredClassLoader("io.micrometer"))
                .withPropertyValues("autumn.metrics.enabled=true")
                .run(context -> assertTrue(context.getBeansOfType(AutumnMetricsFilter.class).isEmpty()));
    }
}