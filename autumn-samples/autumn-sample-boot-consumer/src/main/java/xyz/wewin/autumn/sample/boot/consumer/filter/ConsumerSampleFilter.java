package xyz.wewin.autumn.sample.boot.consumer.filter;

import org.apache.thrift.TException;
import xyz.wewin.autumn.api.extension.Activate;
import xyz.wewin.autumn.api.extension.AutumnFilter;
import xyz.wewin.autumn.api.extension.AutumnFilterChain;
import xyz.wewin.autumn.api.extension.AutumnInvocation;
import xyz.wewin.autumn.api.extension.AutumnInvoker;

import lombok.extern.slf4j.Slf4j;

/**
 * 消费端过滤器示例：SPI 自动发现（META-INF/services），给隐式参数 tenant 追加后缀并输出调用耗时。
 * <p>
 * 也可以去掉 SPI 文件、改成 Spring {@code @Component}，由 AutumnBeanPostProcessor 自动注册（native-image 零反射）。
 */
@Slf4j
@Activate(group = AutumnFilterChain.CONSUMER, order = 100)
public class ConsumerSampleFilter implements AutumnFilter {

    @Override
    public String name() {
        return "consumer-sample";
    }

    @Override
    public Object invoke(AutumnInvoker next, AutumnInvocation invocation) throws TException {
        String tenant = invocation.getAttachment("tenant");
        invocation.setAttachment("tenant", tenant == null ? "consumer-filter" : tenant + "-consumer-filter");
        long start = System.currentTimeMillis();
        try {
            return next.invoke(invocation);
        } finally {
            log.info("autumn sample consumer filter, method:{}, tenant:{}, cost:{}ms",
                    invocation.getMethodName(), invocation.getAttachment("tenant"),
                    System.currentTimeMillis() - start);
        }
    }
}