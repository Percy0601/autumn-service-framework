package xyz.wewin.autumn.sample.boot.provider.filter;

import org.apache.thrift.TException;
import xyz.wewin.autumn.api.extension.Activate;
import xyz.wewin.autumn.api.extension.AutumnFilter;
import xyz.wewin.autumn.api.extension.AutumnFilterChain;
import xyz.wewin.autumn.api.extension.AutumnInvocation;
import xyz.wewin.autumn.api.extension.AutumnInvoker;

import lombok.extern.slf4j.Slf4j;

/**
 * 服务端过滤器示例：SPI 自动发现（META-INF/services），对 echo 请求的参数做改写并补充隐式参数。
 * <p>
 * 也可以去掉 SPI 文件、改成 Spring {@code @Component}，由 AutumnBeanPostProcessor 自动注册（native-image 零反射）。
 */
@Slf4j
@Activate(group = AutumnFilterChain.PROVIDER, order = 100)
public class ProviderSampleFilter implements AutumnFilter {

    @Override
    public String name() {
        return "provider-sample";
    }

    @Override
    public Object invoke(AutumnInvoker next, AutumnInvocation invocation) throws TException {
        if (invocation.getArguments().length > 0 && invocation.getArgument(0) instanceof String msg) {
            invocation.setArgument(0, msg + "|provider-filter");
        }
        invocation.setAttachment("provider-filter", "boot-provider");
        log.info("autumn sample provider filter, method:{}, tenant:{}",
                invocation.getMethodName(), invocation.getAttachment("tenant"));
        return next.invoke(invocation);
    }
}