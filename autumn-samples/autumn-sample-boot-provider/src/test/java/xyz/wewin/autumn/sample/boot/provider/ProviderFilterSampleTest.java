package xyz.wewin.autumn.sample.boot.provider;

import org.apache.thrift.TMultiplexedProcessor;
import org.apache.thrift.TProcessor;
import org.apache.thrift.protocol.TMultiplexedProtocol;
import org.apache.thrift.server.TServer;
import org.apache.thrift.server.TSimpleServer;
import org.apache.thrift.transport.TServerSocket;
import org.apache.thrift.transport.TSocket;
import org.apache.thrift.transport.TTransport;
import org.apache.thrift.transport.layered.TFramedTransport;
import org.junit.jupiter.api.Test;
import xyz.wewin.autumn.api.config.ServiceConfig;
import xyz.wewin.autumn.api.extension.AttachableBinaryProtocol;
import xyz.wewin.autumn.api.extension.AutumnFilterChain;
import xyz.wewin.autumn.sample.api.SomeService;
import xyz.wewin.autumn.sample.boot.provider.service.SomeServiceImpl;
import xyz.wewin.autumn.sample.boot.provider.service._SomeServiceImplServiceRegister;

import java.net.InetSocketAddress;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 服务端过滤器示例测试：生成装配器 + SPI 过滤器 + 真实 TCP。
 */
class ProviderFilterSampleTest {

    @Test
    void providerFilterIsDiscoveredBySpiAndRewritesEchoArgument() throws Exception {
        AutumnFilterChain.reset();

        ServiceConfig<?> serviceConfig = new _SomeServiceImplServiceRegister().build(new SomeServiceImpl());
        TMultiplexedProcessor multiplexed = new TMultiplexedProcessor();
        multiplexed.registerProcessor(serviceConfig.getInterfaceClass().getName(),
                (TProcessor) serviceConfig.getRef());

        TServerSocket serverTransport = new TServerSocket(new InetSocketAddress("127.0.0.1", 0));
        int port = serverTransport.getServerSocket().getLocalPort();
        TServer server = new TSimpleServer(new TServer.Args(serverTransport)
                .processor(multiplexed)
                .transportFactory(new TFramedTransport.Factory())
                .protocolFactory(new AttachableBinaryProtocol.Factory()));
        Thread serverThread = new Thread(server::serve, "provider-filter-sample-server");
        serverThread.setDaemon(true);
        serverThread.start();
        try {
            for (int i = 0; i < 50 && !server.isServing(); i++) {
                Thread.sleep(20);
            }
            assertTrue(server.isServing(), "sample provider server did not start");

            TSocket socket = new TSocket("127.0.0.1", port);
            socket.setConnectTimeout(2000);
            socket.setTimeout(3000);
            TTransport transport = new TFramedTransport(socket);
            try {
                transport.open();
                AttachableBinaryProtocol protocol = new AttachableBinaryProtocol(transport);
                protocol.setExplicitAttachment(Map.of("tenant", "sample-consumer"));
                SomeService.Client client = new SomeService.Client(new TMultiplexedProtocol(
                        protocol, SomeService.Iface.class.getName()));
                String result = client.echo("hello");
                assertTrue(result.contains("hello|provider-filter"), result);
                assertTrue(result.contains("[tenant:sample-consumer]"), result);
            } finally {
                transport.close();
            }
        } finally {
            server.stop();
            serverTransport.close();
            AutumnFilterChain.reset();
        }
    }
}