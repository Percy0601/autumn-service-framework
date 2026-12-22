package xyz.wewin.autumn.api.extension;

import org.apache.thrift.TException;

/**
 * 过滤器链上的下一个节点：后续过滤器，或链尾的最终调用（远程调用 / 业务实现）。
 *
 * @author baoxin.zhao
 * @date 2026/12/22
 */
@FunctionalInterface
public interface AutumnInvoker {

    /**
     * 继续执行调用；调用多次等价于重试。
     *
     * @param invocation 本次调用上下文，后续节点看到的是同一个实例（参数/隐式参数的修改会生效）
     * @return 调用返回值（void 方法为 null）
     * @throws TException 传输/协议/业务异常
     */
    Object invoke(AutumnInvocation invocation) throws TException;
}