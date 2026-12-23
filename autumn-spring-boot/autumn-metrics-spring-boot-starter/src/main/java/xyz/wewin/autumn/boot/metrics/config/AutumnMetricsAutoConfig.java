package xyz.wewin.autumn.boot.metrics.config;

import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;

import io.micrometer.core.instrument.MeterRegistry;

import xyz.wewin.autumn.boot.metrics.AutumnMetricsFilter;

/**
 * 指标 Filter 条件装配（独立 starter，默认不启用）。
 *
 * <p>生效条件：</p>
 * <ol>
 *   <li>classpath 存在 {@code MeterRegistry}（本 starter 自带 spring-boot-micrometer-metrics + micrometer-core）；</li>
 *   <li>容器中存在 {@code MeterRegistry} Bean；</li>
 *   <li>显式配置 {@code autumn.metrics.enabled=true}（默认 false，没有配置就不启用）。</li>
 * </ol>
 *
 * <p>仅引入依赖或配置都不会自动打开；注册出的 {@link AutumnMetricsFilter} 为普通 Spring Bean，由
 * {@code AutumnBeanPostProcessor} 自动加入过滤器链。</p>
 *
 * @author baoxin.zhao
 * @date 2026/12/23
 */
@AutoConfiguration(afterName = {
        "org.springframework.boot.micrometer.metrics.autoconfigure.MetricsAutoConfiguration",
        "org.springframework.boot.micrometer.metrics.autoconfigure.SimpleMetricsExportAutoConfiguration"
})
@ConditionalOnClass(name = "io.micrometer.core.instrument.MeterRegistry")
public class AutumnMetricsAutoConfig {

    @Bean
    @ConditionalOnBean(MeterRegistry.class)
    @ConditionalOnMissingBean(AutumnMetricsFilter.class)
    @ConditionalOnProperty(prefix = "autumn.metrics", name = "enabled", havingValue = "true")
    public AutumnMetricsFilter autumnMetricsFilter(MeterRegistry meterRegistry) {
        return new AutumnMetricsFilter(meterRegistry);
    }
}