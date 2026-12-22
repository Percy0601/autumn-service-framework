package xyz.wewin.autumn.api.extension.spi;

import org.apache.thrift.TException;
import xyz.wewin.autumn.api.extension.Activate;
import xyz.wewin.autumn.api.extension.AutumnFilter;
import xyz.wewin.autumn.api.extension.AutumnFilterChain;
import xyz.wewin.autumn.api.extension.AutumnInvocation;
import xyz.wewin.autumn.api.extension.AutumnInvoker;

/**
 * 测试用 SPI 过滤器：@Activate 声明只在消费端自动生效，用于验证 ServiceLoader 发现、分组与 order 排序。
 */
@Activate(group = AutumnFilterChain.CONSUMER, order = -50)
public class SpiAutoFilter implements AutumnFilter {

    @Override
    public String name() {
        return "spi-auto";
    }

    @Override
    public Object invoke(AutumnInvoker next, AutumnInvocation invocation) throws TException {
        FilterEvents.TIMELINE.add("spi-auto:before");
        Object result = next.invoke(invocation);
        FilterEvents.TIMELINE.add("spi-auto:after");
        return result;
    }
}