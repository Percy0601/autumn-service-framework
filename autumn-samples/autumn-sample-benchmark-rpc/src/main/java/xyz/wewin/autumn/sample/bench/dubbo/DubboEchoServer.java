package xyz.wewin.autumn.sample.bench.dubbo;

import org.apache.dubbo.config.ApplicationConfig;
import org.apache.dubbo.config.ProtocolConfig;
import org.apache.dubbo.config.RegistryConfig;
import org.apache.dubbo.config.ServiceConfig;
import org.apache.dubbo.config.bootstrap.DubboBootstrap;

/**
 * Dubbo Echo 服务端（不接注册中心，直接以 dubbo 协议暴露端口），供 benchmarker 横评使用。
 *
 * <p>用法：{@code java ... DubboEchoServer --port 20880}，默认端口 20880。</p>
 *
 * @author baoxin.zhao
 */
public class DubboEchoServer {

    public static void main(String[] args) throws Exception {
        int port = 20880;
        for (int i = 0; i < args.length; i++) {
            if ("--port".equals(args[i]) && i + 1 < args.length) {
                port = Integer.parseInt(args[++i]);
            }
        }
        ServiceConfig<DubboEchoService> service = new ServiceConfig<>();
        service.setInterface(DubboEchoService.class);
        service.setRef(new DubboEchoServiceImpl());

        DubboBootstrap bootstrap = DubboBootstrap.getInstance();
        bootstrap.application(new ApplicationConfig("autumn-dubbo-bench"))
                .registry(new RegistryConfig(RegistryConfig.NO_AVAILABLE))
                .protocol(new ProtocolConfig("dubbo", port))
                .service(service)
                .start();
        System.out.println("dubbo echo server started on port " + port);
        bootstrap.await();
    }
}