package xyz.wewin.autumn.sample.boot.consumer;

import org.apache.thrift.TMultiplexedProcessor;
import org.apache.thrift.transport.TServerSocket;
import org.apache.thrift.transport.layered.TFramedTransport;
import org.apache.thrift.server.TServer;
import org.apache.thrift.server.TSimpleServer;
import org.junit.jupiter.api.Test;
import xyz.wewin.autumn.api.config.ConsumerConfig;
import xyz.wewin.autumn.api.config.ReferenceConfig;
import xyz.wewin.autumn.api.enums.RegistryTypeEnum;
import xyz.wewin.autumn.api.extension.AttachableBinaryProtocol;
import xyz.wewin.autumn.api.extension.AttachableProcessor;
import xyz.wewin.autumn.api.extension.AttachmentContext;
import xyz.wewin.autumn.api.extension.AutumnFilterChain;
import xyz.wewin.autumn.core.pool.AutumnPool;
import xyz.wewin.autumn.sample.api.SomeService;
import xyz.wewin.autumn.sample.api._SomeServiceProxy;

import java.lang.reflect.Proxy;
import java.net.InetSocketAddress;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 消费端过滤器示例测试：生成代理 + SPI 过滤器 + 真实 TCP。
 */
class ConsumerFilterSampleTest {

    @Test
    void consumerFilterIsDiscoveredBySpiAndRewritesAttachmentBeforeSend() throws Exception {
        AutumnFilterChain.reset();
        AttachmentContext.clear();

        SomeService.Iface handler = (SomeService.Iface) Proxy.newProxyInstance(
                SomeService.Iface.class.getClassLoader(),
                new Class<?>[]{SomeService.Iface.class},
                (proxy, method, args) -> {
                    String arg = args == null || args.length == 0 ? "" : String.valueOf(args[0]);
                    return "arg=" + arg + ",tenant=" + AttachmentContext.get("tenant");
                });
        TServerSocket serverTransport = new TServerSocket(new InetSocketAddress("127.0.0.1", 0));
        int port = serverTransport.getServerSocket().getLocalPort();
        TMultiplexedProcessor multiplexed = new TMultiplexedProcessor();
        multiplexed.registerProcessor(SomeService.Iface.class.getName(),
                new AttachableProcessor(new SomeService.Processor<SomeService.Iface>(handler)));
        TServer server = new TSimpleServer(new TServer.Args(serverTransport)
                .processor(multiplexed)
                .transportFactory(new TFramedTransport.Factory())
                .protocolFactory(new AttachableBinaryProtocol.Factory()));
        Thread serverThread = new Thread(server::serve, "consumer-filter-sample-server");
        serverThread.setDaemon(true);
        serverThread.start();
        try {
            for (int i = 0; i < 50 && !server.isServing(); i++) {
                Thread.sleep(20);
            }
            assertTrue(server.isServing(), "sample server did not start");

            ReferenceConfig<?> referenceConfig = new ReferenceConfig<>();
            referenceConfig.setName("provider-consul");
            referenceConfig.setRegistryTypeEnum(RegistryTypeEnum.DIRECT);
            ConsumerConfig instance = new ConsumerConfig();
            instance.setName("provider-consul");
            instance.setIp("127.0.0.1");
            instance.setPort(port);
            referenceConfig.setInstances(List.of(instance));
            referenceConfig.setPoolTimeout(2000L);
            referenceConfig.setConnectionTimeout(2000L);
            referenceConfig.setSocketTimeout(3000L);
            AutumnPool.getInstance().referenceConfig(referenceConfig);

            AttachmentContext.put("tenant", "smoke");
            SomeService.Iface proxy = new _SomeServiceProxy("provider-consul");
            String result = proxy.echo("hello");
            assertEquals("arg=hello,tenant=smoke-consumer-filter", result);
            // 过滤器只改写本次调用副本，不污染调用线程上下文
            assertEquals("smoke", AttachmentContext.get("tenant"));
        } finally {
            server.stop();
            serverTransport.close();
            AttachmentContext.clear();
            AutumnFilterChain.reset();
        }
    }
}