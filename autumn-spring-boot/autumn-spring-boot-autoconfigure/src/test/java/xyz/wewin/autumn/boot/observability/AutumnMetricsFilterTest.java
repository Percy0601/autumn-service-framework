package xyz.wewin.autumn.boot.observability;

import java.util.Map;

import org.apache.thrift.TApplicationException;
import org.apache.thrift.TException;
import org.apache.thrift.transport.TTransportException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import io.micrometer.core.instrument.Timer;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;

import xyz.wewin.autumn.api.extension.AutumnFilterChain;
import xyz.wewin.autumn.api.extension.AutumnInvocation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Micrometer 指标过滤器：成功/异常分类的 outcome 标签与计时。纯单元测试，不依赖 Spring 容器。
 */
class AutumnMetricsFilterTest {

    private static final String SERVICE = "com.sample.Service$Iface";

    private SimpleMeterRegistry registry;
    private AutumnMetricsFilter filter;

    @BeforeEach
    void setUp() {
        registry = new SimpleMeterRegistry();
        filter = new AutumnMetricsFilter(registry);
    }

    @AfterEach
    void tearDown() {
        registry.close();
    }

    @Test
    void successRecordsDurationWithLowCardinalityTags() throws Exception {
        AutumnInvocation invocation = invocation(AutumnFilterChain.CONSUMER, "echo");

        Object result = filter.invoke(inv -> "ok", invocation);

        assertEquals("ok", result);
        Timer timer = timer("consumer", "echo", AutumnMetricsFilter.OUTCOME_SUCCESS);
        assertNotNull(timer, "success timer should exist");
        assertEquals(1, timer.count());
        assertEquals(AutumnMetricsFilter.METRIC_DURATION, timer.getId().getName());
        assertEquals("Duration of Autumn RPC invocations", timer.getId().getDescription());
    }

    @Test
    void applicationExceptionIsTaggedAndRethrown() {
        TApplicationException failure = new TApplicationException(TApplicationException.UNKNOWN_METHOD, "no method");
        AutumnInvocation invocation = invocation(AutumnFilterChain.CONSUMER, "echo");

        TApplicationException thrown = assertThrows(TApplicationException.class,
                () -> filter.invoke(inv -> { throw failure; }, invocation));

        assertSame(failure, thrown);
        assertNotNull(timer("consumer", "echo", AutumnMetricsFilter.OUTCOME_APPLICATION_ERROR));
        assertEquals(1, timer("consumer", "echo", AutumnMetricsFilter.OUTCOME_APPLICATION_ERROR).count());
    }

    @Test
    void transportExceptionIsTaggedTransportError() {
        TTransportException failure = new TTransportException(TTransportException.TIMED_OUT, "read timeout");
        AutumnInvocation invocation = invocation(AutumnFilterChain.CONSUMER, "echo");

        TException thrown = assertThrows(TTransportException.class,
                () -> filter.invoke(inv -> { throw failure; }, invocation));

        assertSame(failure, thrown);
        assertEquals(1, timer("consumer", "echo", AutumnMetricsFilter.OUTCOME_TRANSPORT_ERROR).count());
    }

    @Test
    void declaredServiceExceptionIsTaggedServiceError() {
        TException failure = new TException("business failure");
        AutumnInvocation invocation = invocation(AutumnFilterChain.PROVIDER, "echo");

        assertThrows(TException.class, () -> filter.invoke(inv -> { throw failure; }, invocation));

        assertEquals(1, timer("provider", "echo", AutumnMetricsFilter.OUTCOME_SERVICE_ERROR).count());
    }

    @Test
    void runtimeExceptionIsTaggedErrorAndStillTimed() {
        AutumnInvocation invocation = invocation(AutumnFilterChain.PROVIDER, "echo");

        assertThrows(IllegalStateException.class,
                () -> filter.invoke(inv -> { throw new IllegalStateException("boom"); }, invocation));

        assertEquals(1, timer("provider", "echo", AutumnMetricsFilter.OUTCOME_ERROR).count());
    }

    private Timer timer(String side, String method, String outcome) {
        return registry.find(AutumnMetricsFilter.METRIC_DURATION)
                .tag("side", side)
                .tag("service", SERVICE)
                .tag("method", method)
                .tag("outcome", outcome)
                .timer();
    }

    private static AutumnInvocation invocation(String side, String method) {
        return new AutumnInvocation(side, "demo-app", SERVICE, method,
                new Class<?>[]{String.class}, new Object[]{"hi"}, Map.of("tenant", "acme"));
    }
}