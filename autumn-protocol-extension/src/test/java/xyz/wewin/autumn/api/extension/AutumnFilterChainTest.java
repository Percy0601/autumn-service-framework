package xyz.wewin.autumn.api.extension;

import org.apache.thrift.TException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import xyz.wewin.autumn.api.extension.spi.FilterEvents;
import xyz.wewin.autumn.api.util.AutumnException;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 过滤器链单元测试：SPI / @Activate 分组与排序、参数与隐式参数改写、短路、异常传播、服务端 wrapProvider 回退。
 */
class AutumnFilterChainTest {

    private static final String SERVICE = "com.sample.FilterSample$Iface";

    private final List<String> events = FilterEvents.TIMELINE;

    @BeforeEach
    void setUp() {
        AutumnFilterChain.reset();
        FilterEvents.TIMELINE.clear();
        AttachmentContext.clear();
    }

    @AfterEach
    void tearDown() {
        AutumnFilterChain.reset();
        FilterEvents.TIMELINE.clear();
        AttachmentContext.clear();
    }

    private static List<String> filterNames(AutumnFilterChain chain) {
        return chain.getFilters().stream().map(AutumnFilter::name).toList();
    }

    /** 记录 before/after 的通用测试过滤器（同一类可注册多个实例，各自带 tag） */
    static class RecordingFilter implements AutumnFilter {
        private final String tag;

        RecordingFilter(String tag) {
            this.tag = tag;
        }

        @Override
        public Object invoke(AutumnInvoker next, AutumnInvocation invocation) throws TException {
            FilterEvents.TIMELINE.add(tag + ":before");
            Object result = next.invoke(invocation);
            FilterEvents.TIMELINE.add(tag + ":after");
            return result;
        }
    }

    @Test
    void spiAutoActivatedFilterAppliesOnlyToDeclaredGroup() {
        assertTrue(filterNames(AutumnFilterChain.of(AutumnFilterChain.CONSUMER, SERVICE)).contains("spi-auto"));
        assertTrue(AutumnFilterChain.of(AutumnFilterChain.PROVIDER, SERVICE).isEmpty());
    }

    @Test
    void filtersRunInOrderAcrossSpiAndProgrammaticRegistration() throws TException {
        AutumnFilterChain.register(AutumnFilterChain.CONSUMER, new RecordingFilter("late"), 10);
        AutumnFilterChain.register(AutumnFilterChain.CONSUMER, new RecordingFilter("early"), -100);
        // 只注册在服务端的过滤器不应出现在消费端链里
        AutumnFilterChain.register(AutumnFilterChain.PROVIDER, new RecordingFilter("provider-only"), -200);

        AutumnInvocation invocation = new AutumnInvocation(AutumnFilterChain.CONSUMER, "svc", SERVICE, "echo",
                new Class<?>[]{String.class}, new Object[]{"x"}, AttachmentContext.snapshot());
        Object result = AutumnFilterChain.of(AutumnFilterChain.CONSUMER, SERVICE).invoke(inv -> {
            events.add("terminal");
            return "ok";
        }, invocation);

        assertEquals("ok", result);
        assertEquals(List.of("early:before", "spi-auto:before", "late:before", "terminal",
                "late:after", "spi-auto:after", "early:after"), events);
    }

    @Test
    void filterCanRewriteArgumentsAttachmentsAndResult() throws TException {
        AutumnFilterChain.register(AutumnFilterChain.CONSUMER, (next, invocation) -> {
            invocation.setArgument(0, invocation.<String>getArgument(0) + "-arg");
            invocation.setAttachment("tenant", "from-filter");
            invocation.setAttachment("remove-me", null);
            return "filtered:" + next.invoke(invocation);
        }, -10);

        AttachmentContext.put("tenant", "original");
        AttachmentContext.put("remove-me", "x");
        List<Object> seen = new ArrayList<>();
        AutumnInvocation[] captured = new AutumnInvocation[1];

        String value = AutumnFilterChain.invokeConsumer("svc", SampleIface.class, "echo",
                new Class<?>[]{String.class}, new Object[]{"hello"}, invocation -> {
                    captured[0] = invocation;
                    seen.add(invocation.getArgument(0));
                    seen.add(invocation.getAttachment("tenant"));
                    seen.add(invocation.getAttachment("remove-me"));
                    invocation.setAttachment("out", "1");
                    return "resp";
                });

        assertEquals("filtered:resp", value);
        assertEquals(java.util.Arrays.asList("hello-arg", "from-filter", null), seen);
        assertEquals("1", captured[0].getAttachment("out"));
        assertEquals("from-filter", captured[0].getAttachment("tenant"));
        // 消费端过滤器只改写本次调用副本，不污染调用线程的 ThreadLocal
        assertEquals("original", AttachmentContext.get("tenant"));
        assertEquals("x", AttachmentContext.get("remove-me"));
    }

    @Test
    void consumerInvocationCarriesSideReferService() throws TException {
        AutumnFilterChain.register(AutumnFilterChain.CONSUMER, (next, invocation) -> {
            invocation.setAttachment("tenant", "changed");
            return next.invoke(invocation);
        }, 0);

        List<String> seen = new ArrayList<>();
        AutumnFilterChain.invokeConsumer("svc", SampleIface.class, "echo", new Class<?>[]{String.class},
                new Object[]{"a"}, invocation -> {
                    seen.add(invocation.getSide());
                    seen.add(invocation.getRefer());
                    seen.add(invocation.getService());
                    seen.add(invocation.getAttachment("tenant"));
                    return null;
                });

        assertEquals(List.of(AutumnFilterChain.CONSUMER, "svc", SampleIface.class.getName(), "changed"), seen);
    }

    @Test
    void filterCanShortCircuitSuccessAndFailure() throws TException {
        List<Object> terminalCalls = new CopyOnWriteArrayList<>();
        AutumnFilterChain.register(AutumnFilterChain.CONSUMER, (next, invocation) -> "cached", 0);

        String cached = AutumnFilterChain.invokeConsumer("svc", SampleIface.class, "echo",
                new Class<?>[]{String.class}, new Object[]{"a"}, invocation -> {
                    terminalCalls.add(invocation.getArgument(0));
                    return "remote";
                });
        assertEquals("cached", cached);
        assertTrue(terminalCalls.isEmpty());

        AutumnFilterChain.reset();
        AutumnFilterChain.register(AutumnFilterChain.CONSUMER, (next, invocation) -> {
            throw new AutumnException("denied");
        }, 0);
        AutumnException denied = assertThrows(AutumnException.class, () -> AutumnFilterChain.invokeConsumer(
                "svc", SampleIface.class, "echo", new Class<?>[]{String.class}, new Object[]{"a"},
                invocation -> "remote"));
        assertEquals("denied", denied.getMessage());
    }

    @Test
    void exceptionsPropagateUnchanged() {
        AutumnFilterChain.register(AutumnFilterChain.CONSUMER, (next, invocation) -> {
            throw new TException("transport");
        }, 0);
        TException te = assertThrows(TException.class, () -> AutumnFilterChain.invokeConsumer(
                "svc", SampleIface.class, "echo", new Class<?>[]{String.class}, new Object[]{"a"},
                invocation -> "remote"));
        assertEquals(TException.class, te.getClass());
        assertEquals("transport", te.getMessage());

        AutumnFilterChain.reset();
        AutumnFilterChain.register(AutumnFilterChain.CONSUMER, (next, invocation) -> next.invoke(invocation), 0);
        IllegalStateException bug = assertThrows(IllegalStateException.class, () -> AutumnFilterChain.invokeConsumer(
                "svc", SampleIface.class, "echo", new Class<?>[]{String.class}, new Object[]{"a"},
                invocation -> {
                    throw new IllegalStateException("remote-bug");
                }));
        assertEquals("remote-bug", bug.getMessage());
    }

    @Test
    void providerInvokeExposesFilteredAttachmentsToContext() throws TException {
        AttachmentContext.put("tenant", "edge");
        List<Object> seen = new ArrayList<>();
        AutumnFilterChain.register(AutumnFilterChain.PROVIDER, (next, invocation) -> {
            invocation.setArgument(0, invocation.<String>getArgument(0) + "-p");
            invocation.setAttachment("tenant", "provider-filtered");
            return next.invoke(invocation);
        }, 0);

        String value = AutumnFilterChain.invokeProvider(SampleIface.class, "echo",
                new Class<?>[]{String.class}, new Object[]{"arg"}, invocation -> {
                    seen.add(invocation.getArgument(0));
                    seen.add(AttachmentContext.get("tenant"));
                    return "done";
                });

        assertEquals("done", value);
        assertEquals(List.of("arg-p", "provider-filtered"), seen);
    }

    @Test
    void providerWithoutFiltersSeesOriginalAttachmentContext() throws TException {
        AttachmentContext.put("tenant", "edge");
        List<Object> seen = new ArrayList<>();
        String value = AutumnFilterChain.invokeProvider(SampleIface.class, "echo",
                new Class<?>[]{String.class}, new Object[]{"arg"}, invocation -> {
                    seen.add(AttachmentContext.get("tenant"));
                    return "done";
                });
        assertEquals("done", value);
        assertEquals(List.of("edge"), seen);
    }

    @Test
    void wrapProviderRunsFiltersAndDelegatesReturnValuesAndExceptions() throws TException {
        AutumnFilterChain.register(AutumnFilterChain.PROVIDER, (next, invocation) -> {
            if (invocation.getArguments().length > 0 && invocation.getArgument(0) instanceof Integer value) {
                invocation.setArgument(0, value + 1);
            }
            return next.invoke(invocation);
        }, 0);
        SampleIface delegate = new SampleIface() {
            @Override
            public String echo(String value) throws TException {
                return "echo:" + value;
            }

            @Override
            public int twice(int value) throws TException {
                return value * 2;
            }

            @Override
            public void boom() throws TException {
                throw new TException("boom");
            }
        };

        SampleIface proxy = (SampleIface) AutumnFilterChain.wrapProvider(SampleIface.class, delegate);
        assertEquals("echo:a", proxy.echo("a"));
        assertEquals(6, proxy.twice(2));
        TException thrown = assertThrows(TException.class, proxy::boom);
        assertEquals("boom", thrown.getMessage());
        assertEquals(proxy, proxy);
        assertEquals(proxy.hashCode(), System.identityHashCode(proxy));
    }

    @Test
    void invalidRegistrationAndSideRejected() {
        assertThrows(IllegalArgumentException.class,
                () -> AutumnFilterChain.register(AutumnFilterChain.CONSUMER, null, 0));
        assertThrows(IllegalArgumentException.class, () -> AutumnFilterChain.of("client", SERVICE));
        AutumnFilterChain.register((AutumnFilter) null);
    }

    @Test
    void chainIsCachedPerSideAndServiceAndInvalidatedOnRegister() {
        AutumnFilterChain first = AutumnFilterChain.of(AutumnFilterChain.PROVIDER, SERVICE);
        assertSame(first, AutumnFilterChain.of(AutumnFilterChain.PROVIDER, SERVICE));
        assertFalse(first.equals(AutumnFilterChain.of(AutumnFilterChain.PROVIDER, "other$Iface")));

        AutumnFilterChain.register(AutumnFilterChain.PROVIDER, new RecordingFilter("new"), 0);
        assertFalse(AutumnFilterChain.of(AutumnFilterChain.PROVIDER, SERVICE).isEmpty());
    }

    public interface SampleIface {
        String echo(String value) throws TException;

        int twice(int value) throws TException;

        void boom() throws TException;
    }
}