package xyz.wewin.autumn.boot.config;

import io.micrometer.core.instrument.MeterRegistry;
import io.opentelemetry.api.GlobalOpenTelemetry;
import io.opentelemetry.api.OpenTelemetry;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.ImportRuntimeHints;
import org.springframework.context.annotation.Role;
import org.springframework.core.env.Environment;

import xyz.wewin.autumn.boot.AutumnBeanPostProcessor;
import xyz.wewin.autumn.boot.AutumnLifecycle;
import xyz.wewin.autumn.boot.aot.AutumnRuntimeHints;
import xyz.wewin.autumn.boot.observability.AutumnMetricsFilter;
import xyz.wewin.autumn.boot.observability.AutumnTracingFilter;

/**
 * autumn spring boot auto configuration.
 *
 * <pre>
 * 1、bind autumn.* properties into AutumnProperties
 * 2、register AutumnBeanPostProcessor to handle @Export / @Reference
 * 3、register AutumnLifecycle to start/stop autumn framework with spring context
 * 4、register optional observability filters (Micrometer metrics / OpenTelemetry tracing)
 *    only when the corresponding API is on the classpath
 * </pre>
 *
 * @author baoxin.zhao
 * @date 2026/11/3
 */
@AutoConfiguration(afterName = {
        "org.springframework.boot.micrometer.metrics.autoconfigure.MetricsAutoConfiguration",
        "org.springframework.boot.micrometer.metrics.autoconfigure.SimpleMetricsExportAutoConfiguration",
        "org.springframework.boot.actuate.autoconfigure.metrics.MetricsAutoConfiguration"
})
@ImportRuntimeHints(AutumnRuntimeHints.class)
public class AutumnAutoConfig {

    @Bean
    @ConfigurationProperties(prefix = "autumn")
    @Role(BeanDefinition.ROLE_INFRASTRUCTURE)
    public static AutumnProperties autumnProperties() {
        return new AutumnProperties();
    }

    @Bean
    public static AutumnBeanPostProcessor autumnBeanPostProcessor(AutumnProperties properties) {
        return new AutumnBeanPostProcessor(properties);
    }

    @Bean
    public AutumnLifecycle autumnLifecycle(Environment environment) {
        return new AutumnLifecycle(environment);
    }

    /**
     * Micrometer 指标过滤器：仅当 classpath 存在 micrometer-core 且容器中已有 MeterRegistry 时装配。
     * 由 AutumnBeanPostProcessor 自动注册进过滤器链（@Activate 指定消费端 + 服务端）。
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(name = "io.micrometer.core.instrument.MeterRegistry")
    static class MetricsConfiguration {

        @Bean
        @ConditionalOnBean(MeterRegistry.class)
        @ConditionalOnMissingBean(AutumnMetricsFilter.class)
        @ConditionalOnProperty(prefix = "autumn.metrics", name = "enabled", matchIfMissing = true)
        public AutumnMetricsFilter autumnMetricsFilter(MeterRegistry meterRegistry) {
            return new AutumnMetricsFilter(meterRegistry);
        }
    }

    /**
     * OpenTelemetry 追踪过滤器：仅当 classpath 存在 opentelemetry-api 时装配。
     * 容器中有 OpenTelemetry Bean 用该 Bean，否则退回 GlobalOpenTelemetry（javaagent / 全局 SDK 模式）。
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(name = "io.opentelemetry.api.OpenTelemetry")
    static class TracingConfiguration {

        @Bean
        @ConditionalOnMissingBean(AutumnTracingFilter.class)
        @ConditionalOnProperty(prefix = "autumn.tracing", name = "enabled", matchIfMissing = true)
        public AutumnTracingFilter autumnTracingFilter(ObjectProvider<OpenTelemetry> openTelemetryProvider) {
            return new AutumnTracingFilter(openTelemetryProvider.getIfAvailable(GlobalOpenTelemetry::get));
        }
    }
}