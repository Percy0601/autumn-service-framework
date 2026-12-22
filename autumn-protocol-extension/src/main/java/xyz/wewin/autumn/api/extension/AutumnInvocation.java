package xyz.wewin.autumn.api.extension;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 一次 RPC 调用的上下文，语义对齐 Dubbo 的 {@code Invocation}（保持纯数据结构，零反射、native-image 友好）。
 *
 * <ul>
 *   <li>消费端：attachments 初始为调用线程 {@link AttachmentContext#snapshot()} 的副本；过滤器修改后由
 *       生成代理在建立连接时以 {@link #getAttachments()} 作为出站 field-0 发送；</li>
 *   <li>服务端：attachments 为请求 field-0 解析出的隐式参数；过滤器修改后会在业务实现执行前同步回
 *       {@link AttachmentContext}，业务代码与下游 RPC 读到修改后的值。</li>
 * </ul>
 *
 * @author baoxin.zhao
 * @date 2026/12/22
 */
public final class AutumnInvocation {

    /** 执行侧：provider / consumer，取值见 {@link AutumnFilterChain#PROVIDER} / {@link AutumnFilterChain#CONSUMER} */
    private final String side;
    /** 消费端注册中心服务名（ReferenceConfig#name），服务端为 null */
    private final String refer;
    /** thrift 接口全限定名（multiplexed service 名），如 com.x.SomeService$Iface */
    private final String service;
    private final String method;
    private final Class<?>[] parameterTypes;
    private Object[] arguments;
    private final Map<String, String> attachments = new LinkedHashMap<>();

    public AutumnInvocation(String side, String refer, String service, String method,
                            Class<?>[] parameterTypes, Object[] arguments, Map<String, String> attachments) {
        this.side = side;
        this.refer = refer;
        this.service = service;
        this.method = method;
        this.parameterTypes = parameterTypes == null ? new Class<?>[0] : parameterTypes;
        this.arguments = arguments == null ? new Object[0] : arguments;
        if (attachments != null) {
            attachments.forEach((key, value) -> {
                if (key != null && value != null) {
                    this.attachments.put(key, value);
                }
            });
        }
    }

    public String getSide() {
        return side;
    }

    public String getRefer() {
        return refer;
    }

    public String getService() {
        return service;
    }

    public String getMethodName() {
        return method;
    }

    public Class<?>[] getParameterTypes() {
        return parameterTypes;
    }

    /** 当前参数数组（可原地修改，或配合 {@link #setArguments(Object[])} 整体替换）。 */
    public Object[] getArguments() {
        return arguments;
    }

    public void setArguments(Object[] arguments) {
        this.arguments = arguments == null ? new Object[0] : arguments;
    }

    /** 取第 index 个参数，类型由调用方目标类型推断（原始类型自动拆箱）。 */
    @SuppressWarnings("unchecked")
    public <T> T getArgument(int index) {
        return (T) arguments[index];
    }

    public void setArgument(int index, Object value) {
        arguments[index] = value;
    }

    /** 隐式参数（thrift field-0 attachment）。返回只读视图，修改请用 {@link #setAttachment}。 */
    public Map<String, String> getAttachments() {
        return Collections.unmodifiableMap(attachments);
    }

    public String getAttachment(String key) {
        return key == null ? null : attachments.get(key);
    }

    /** 设置隐式参数；value 为 null 等价于移除。 */
    public void setAttachment(String key, String value) {
        if (key == null || key.isEmpty()) {
            return;
        }
        if (value == null) {
            attachments.remove(key);
        } else {
            attachments.put(key, value);
        }
    }

    public String removeAttachment(String key) {
        return key == null ? null : attachments.remove(key);
    }

    @Override
    public String toString() {
        return "AutumnInvocation{side=" + side + ", refer=" + refer + ", service=" + service
                + ", method=" + method + ", attachments=" + attachments.keySet() + '}';
    }
}