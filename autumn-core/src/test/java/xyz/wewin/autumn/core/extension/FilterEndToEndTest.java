package xyz.wewin.autumn.core.extension;

import org.apache.thrift.TException;
import org.apache.thrift.TMultiplexedProcessor;
import org.apache.thrift.protocol.TMultiplexedProtocol;
import org.apache.thrift.server.TServer;
import org.apache.thrift.server.TSimpleServer;
import org.apache.thrift.transport.TServerSocket;
import org.apache.thrift.transport.TSocket;
import org.apache.thrift.transport.TTransport;
import org.apache.thrift.transport.layered.TFramedTransport;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import xyz.wewin.autumn.api.ControlApi;
import xyz.wewin.autumn.api.extension.AttachableBinaryProtocol;
import xyz.wewin.autumn.api.extension.AttachableProcessor;
import xyz.wewin.autumn.api.extension.AttachmentContext;
import xyz.wewin.autumn.api.extension.AutumnFilterChain;
import xyz.wewin.autumn.api.util.AutumnException;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.net.InetSocketAddress;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 过滤器链端到端测试：真实 TCP + 多路复用 + field-0 attachment。
 * 服务端用与生成装配器一致的 invokeProvider 包装业务实现，消费端用与生成代理一致的 invokeConsumer + 显式 attachment 调用。
 */
class FilterEndToEndTest {

    private final List<String> timeline = new CopyOnWriteArrayList<>();
    private final AtomicInteger serverCalls = new AtomicInteger();
    private TServer server;
    private TServerSocket serverTransport;
    private int port;

    @BeforeEach
    void setUp() throws Exception {
        AutumnFilterChain.reset();
        AttachmentContext.clear();

        ControlApi.Iface delegate = (ControlApi.Iface) Proxy.newProxyInstance(
                ControlApi.Iface.class.getClassLoader(),
                new Class<?>[]{ControlApi.Iface.class},
                (proxy, method, args) -> {
                    serverCalls.incrementAndGet();
                    timeline.add("server");
                    String arg = args == null || args.length == 0 ? "" : String.valueOf(args[0]);
                    return "arg=" + arg + ",tenant=" + AttachmentContext.get("tenant");
                });
        ControlApi.Iface filtered = (ControlApi.Iface) Proxy.newProxyInstance(
                ControlApi.Iface.class.getClassLoader(),
                new Class<?>[]{ControlApi.Iface.class},
                (proxy, method, args) -> {
                    if (method.getDeclaringClass() == Object.class) {
                        return method.invoke(delegate, args);
                    }
                    Object[] arguments = args == null ? new Object[0] : args;
                    return AutumnFilterChain.invokeProvider(ControlApi.Iface.class, method.getName(),
                            method.getParameterTypes(), arguments,
                            invocation -> invokeDelegate(delegate, method, invocation.getArguments()));
                });

        serverTransport = new TServerSocket(new InetSocketAddress("127.0.0.1", 0));
        port = serverTransport.getServerSocket().getLocalPort();
        TMultiplexedProcessor multiplexed = new TMultiplexedProcessor();
        multiplexed.registerProcessor(ControlApi.Iface.class.getName(),
                new AttachableProcessor(new ControlApi.Processor<ControlApi.Iface>(filtered)));
        server = new TSimpleServer(new TServer.Args(serverTransport)
                .processor(multiplexed)
                .transportFactory(new TFramedTransport.Factory())
                .protocolFactory(new AttachableBinaryProtocol.Factory()));
        Thread serverThread = new Thread(server::serve, "filter-e2e-test-server");
        serverThread.setDaemon(true);
        serverThread.start();
        for (int i = 0; i < 50 && !server.isServing(); i++) {
            Thread.sleep(20);
        }
        assertTrue(server.isServing(), "test thrift server did not start");
    }

    @AfterEach
    void tearDown() {
        if (server != null) {
            server.stop();
        }
        if (serverTransport != null) {
            serverTransport.close();
        }
        AutumnFilterChain.reset();
        AttachmentContext.clear();
    }

    @Test
    void consumerAndProviderFiltersRewriteArgumentsAndAttachmentsOverRealTcp() throws Exception {
        AutumnFilterChain.register(AutumnFilterChain.CONSUMER, (next, invocation) -> {
            timeline.add("consumer:before");
            invocation.setArgument(0, invocation.<String>getArgument(0) + "-c");
            invocation.setAttachment("tenant", "consumer-tenant");
            Object result = next.invoke(invocation);
            timeline.add("consumer:after");
            return result;
        }, -10);
        AutumnFilterChain.register(AutumnFilterChain.PROVIDER, (next, invocation) -> {
            timeline.add("provider:before");
            assertEquals("consumer-tenant", invocation.getAttachment("tenant"),
                    "消费端过滤器改写的隐式参数应随 field-0 到达服务端");
            invocation.setArgument(0, invocation.<String>getArgument(0) + "-p");
            invocation.setAttachment("tenant", "provider-tenant");
            Object result = next.invoke(invocation);
            timeline.add("provider:after");
            return result;
        }, -20);

        AttachmentContext.put("tenant", "caller-tenant");
        String value = callHealth("token");

        assertEquals("arg=token-c-p,tenant=provider-tenant", value);
        assertEquals(List.of("consumer:before", "provider:before", "server", "provider:after", "consumer:after"),
                timeline);
        assertEquals(1, serverCalls.get());
        assertEquals("caller-tenant", AttachmentContext.get("tenant"));
    }

    @Test
    void consumerFilterShortCircuitSkipsRemoteCall() {
        AutumnFilterChain.register(AutumnFilterChain.CONSUMER, (next, invocation) -> {
            throw new AutumnException("blocked by filter");
        }, 0);

        AutumnException error = assertThrows(AutumnException.class, () -> callHealth("token"));
        assertEquals("blocked by filter", error.getMessage());
        assertEquals(0, serverCalls.get());
        assertTrue(timeline.isEmpty());
    }

    private String callHealth(String token) throws TException {
        return AutumnFilterChain.invokeConsumer("filter-e2e", ControlApi.Iface.class, "health",
                new Class<?>[]{String.class}, new Object[]{token}, invocation -> {
                    TSocket socket = new TSocket("127.0.0.1", port);
                    socket.setConnectTimeout(2000);
                    socket.setTimeout(3000);
                    TTransport transport = new TFramedTransport(socket);
                    try {
                        transport.open();
                        AttachableBinaryProtocol protocol = new AttachableBinaryProtocol(transport);
                        protocol.setExplicitAttachment(invocation.getAttachments());
                        ControlApi.Client client = new ControlApi.Client(new TMultiplexedProtocol(
                                protocol, ControlApi.Iface.class.getName()));
                        return client.health(invocation.getArgument(0));
                    } finally {
                        transport.close();
                    }
                });
    }

    private static Object invokeDelegate(ControlApi.Iface delegate, java.lang.reflect.Method method, Object[] args)
            throws TException {
        try {
            return method.invoke(delegate, args);
        } catch (InvocationTargetException e) {
            Throwable cause = e.getCause();
            if (cause instanceof TException te) {
                throw te;
            }
            if (cause instanceof RuntimeException re) {
                throw re;
            }
            if (cause instanceof Error error) {
                throw error;
            }
            throw new AutumnException("delegate invoke fail", cause);
        } catch (IllegalAccessException e) {
            throw new AutumnException("delegate invoke fail", e);
        }
    }
}