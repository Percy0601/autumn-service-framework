package xyz.wewin.autumn.boot.tracing.config;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;

import io.opentelemetry.api.GlobalOpenTelemetry;
import io.opentelemetry.api.OpenTelemetry;

import xyz.wewin.autumn.boot.tracing.AutumnTracingFilter;

/**
 * OpenTelemetry 追踪 Filter 条件装配（独立 starter，默认不启用）。
 *
 * <p>生效条件：classpath 存在 {@code opentelemetry-api}，且显式配置
 * {@code autumn.tracing.enabled=true}（默认 false，没有配置就不启用）。</p>
 *
 * <p>{@code OpenTelemetry} 来源：容器中有 {@code OpenTelemetry} Bean（如 OpenTelemetry
 * Spring Boot starter）时使用该 Bean，否则退回 {@code GlobalOpenTelemetry.get()}（javaagent /
 * 全局 SDK 模式）；两者都没有时 tracer 为 noop，过滤器为空操作。</p>
 *
 * <p>注册出的 {@link AutumnTracingFilter} 为普通 Spring Bean，由 {@code AutumnBeanPostProcessor}
 * 自动加入过滤器链。</p>
 *
 * @author baoxin.zhao
 * @date 2026/12/23
 */
@AutoConfiguration
@ConditionalOnClass(name = "io.opentelemetry.api.OpenTelemetry")
public class AutumnTracingAutoConfig {

    @Bean
    @ConditionalOnMissingBean(AutumnTracingFilter.class)
    @ConditionalOnProperty(prefix = "autumn.tracing", name = "enabled", havingValue = "true")
    public AutumnTracingFilter autumnTracingFilter(ObjectProvider<OpenTelemetry> openTelemetryProvider) {
        return new AutumnTracingFilter(openTelemetryProvider.getIfAvailable(GlobalOpenTelemetry::get));
    }
}