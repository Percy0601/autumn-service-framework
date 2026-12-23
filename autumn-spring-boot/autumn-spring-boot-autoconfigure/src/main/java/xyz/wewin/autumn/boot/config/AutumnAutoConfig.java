package xyz.wewin.autumn.boot.config;

import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.ImportRuntimeHints;
import org.springframework.context.annotation.Role;
import org.springframework.core.env.Environment;

import xyz.wewin.autumn.boot.AutumnBeanPostProcessor;
import xyz.wewin.autumn.boot.AutumnLifecycle;
import xyz.wewin.autumn.boot.aot.AutumnRuntimeHints;

/**
 * autumn spring boot auto configuration.
 *
 * <pre>
 * 1、bind autumn.* properties into AutumnProperties
 * 2、register AutumnBeanPostProcessor to handle @Export / @Reference
 * 3、register AutumnLifecycle to start/stop autumn framework with spring context
 * </pre>
 *
 * <p>可观测性等可选能力不在此模块装配：metrics 见 {@code autumn-metrics-spring-boot-starter}，
 * tracing 见 {@code autumn-tracing-spring-boot-starter}，本模块不依赖 Micrometer / OpenTelemetry。</p>
 *
 * @author baoxin.zhao
 * @date 2026/11/3
 */
@AutoConfiguration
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
}