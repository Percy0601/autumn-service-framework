package xyz.wewin.autumn.api.extension;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 过滤器自动激活声明，语义对齐 Dubbo 的 {@code @Activate}。
 *
 * <p>标注在 {@link AutumnFilter} 实现类上：通过 SPI、Spring Bean 或
 * {@link AutumnFilterChain#register(AutumnFilter)} 注册后自动在对应侧生效。
 * 未标注时两侧都生效、order 为 0。</p>
 *
 * @author baoxin.zhao
 * @date 2026/12/22
 */
@Documented
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.TYPE)
public @interface Activate {

    /**
     * 生效侧：{@link AutumnFilterChain#PROVIDER} / {@link AutumnFilterChain#CONSUMER}；
     * 缺省或空数组表示两侧都生效。
     */
    String[] group() default {};

    /** 执行顺序，值越小越先执行；同 order 按类全限定名升序，保证顺序确定。 */
    int order() default 0;
}