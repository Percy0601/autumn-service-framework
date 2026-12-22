package xyz.wewin.autumn.api.extension;

import org.apache.thrift.TException;

/**
 * Autumn 过滤器，API 参考 Dubbo {@code org.apache.dubbo.rpc.Filter}，按同步 RPC 简化。
 *
 * <p>过滤器可以作用在消费端（{@link AutumnFilterChain#CONSUMER}）和服务端（{@link AutumnFilterChain#PROVIDER}）：</p>
 * <ul>
 *   <li>调 {@code next.invoke(invocation)} 继续往下走，拿到返回值后可以改写结果；</li>
 *   <li>读写 {@link AutumnInvocation} 的方法参数与隐式参数（attachment）；</li>
 *   <li>不调用 {@code next} 直接返回即短路；抛异常即失败。</li>
 * </ul>
 *
 * <pre>
 * &#64;Activate(group = AutumnFilterChain.PROVIDER, order = -100)
 * public class AuthFilter implements AutumnFilter {
 *     &#64;Override
 *     public Object invoke(AutumnInvoker next, AutumnInvocation invocation) throws TException {
 *         if (invocation.getAttachment("token") == null) {
 *             throw new AutumnException("missing token");
 *         }
 *         invocation.setAttachment("auth-user", "percy");
 *         return next.invoke(invocation);
 *     }
 * }
 * </pre>
 *
 * <p>扩展方式（可叠加）：</p>
 * <ol>
 *   <li>SPI：实现类写进 {@code META-INF/services/xyz.wewin.autumn.api.extension.AutumnFilter}；</li>
 *   <li>Spring：实现类声明为 Spring Bean，{@code AutumnBeanPostProcessor} 会自动注册；</li>
 *   <li>编程式：{@link AutumnFilterChain#register(AutumnFilter)}。</li>
 * </ol>
 *
 * <p>过滤器实例会被链缓存并跨线程复用，实现必须线程安全。</p>
 *
 * @author baoxin.zhao
 * @date 2026/12/22
 */
@FunctionalInterface
public interface AutumnFilter {

    /**
     * 执行过滤逻辑。
     *
     * @param next       链上的下一个节点
     * @param invocation 本次调用上下文（参数、隐式参数可读写）
     * @return 调用返回值（void 方法为 null）
     * @throws TException 传输/协议/业务异常
     */
    Object invoke(AutumnInvoker next, AutumnInvocation invocation) throws TException;

    /** 过滤器名称，默认简单类名（日志/诊断用）。 */
    default String name() {
        return getClass().getSimpleName();
    }
}