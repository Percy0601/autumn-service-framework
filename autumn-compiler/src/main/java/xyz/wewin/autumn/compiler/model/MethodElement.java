package xyz.wewin.autumn.compiler.model;

import lombok.Data;

import java.util.List;

@Data
public class MethodElement {
    private String name;
    private String returnType;
    /** 参数类型（保留泛型，用于方法签名与参数声明） */
    private List<String> paramTypes;
    /** 参数擦除类型（用于 Class 字面量，如 java.util.List&lt;Integer&gt; -&gt; java.util.List） */
    private List<String> rawParamTypes;
    /** 声明抛出的异常类型，用于生成覆盖方法的 throws 子句 */
    private List<String> exceptions;
}