package xyz.wewin.autumn.boot;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import xyz.wewin.autumn.api.extension.Activate;
import xyz.wewin.autumn.api.extension.AutumnFilter;
import xyz.wewin.autumn.api.extension.AutumnFilterChain;
import xyz.wewin.autumn.api.extension.AutumnInvocation;
import xyz.wewin.autumn.api.extension.AutumnInvoker;
import xyz.wewin.autumn.boot.config.AutumnProperties;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Spring Bean 形式的 AutumnFilter 由 AutumnBeanPostProcessor 自动注册进过滤器链。
 */
class AutumnBeanPostProcessorFilterTest {

    @BeforeEach
    void setUp() {
        AutumnFilterChain.reset();
    }

    @AfterEach
    void tearDown() {
        AutumnFilterChain.reset();
    }

    @Test
    void springBeanFilterAutoRegisteredByActivate() {
        AutumnProperties properties = new AutumnProperties();
        properties.setName("filter-test");
        AutumnBeanPostProcessor bpp = new AutumnBeanPostProcessor(properties);

        SpringFilter filter = new SpringFilter();
        bpp.postProcessAfterInitialization(filter, "springFilter");

        assertTrue(AutumnFilterChain.of(AutumnFilterChain.PROVIDER, "com.sample.Service$Iface")
                .getFilters().contains(filter));
        assertFalse(AutumnFilterChain.of(AutumnFilterChain.CONSUMER, "com.sample.Service$Iface")
                .getFilters().contains(filter));

        // 普通 bean 不会被注册
        bpp.postProcessAfterInitialization("plain-bean", "plainBean");
        assertTrue(AutumnFilterChain.of(AutumnFilterChain.PROVIDER, "other$Iface").getFilters().size() == 1);
    }

    @Activate(group = AutumnFilterChain.PROVIDER, order = 5)
    static class SpringFilter implements AutumnFilter {
        @Override
        public Object invoke(AutumnInvoker next, AutumnInvocation invocation) throws org.apache.thrift.TException {
            return next.invoke(invocation);
        }
    }
}