package xyz.wewin.autumn.compiler.model;

import java.util.List;

import lombok.Data;

@Data
public class ExportEntry {
    private String name;
    /**
     * implementation class full name, e.g. xyz.wewin.autumn.sample.service.SomeServiceImpl
     */
    private String implementName;
    /**
     * thrift Iface interface full name, e.g. xyz.wewin.autumn.sample.api.SomeService.Iface
     */
    private String interfaceName;
    private String proxyTypeName;
    private String proxyBeanName;
    private List<TargetMethod> methods;
    /**
     * thrift Iface 接口方法，用于生成带过滤器链的 Iface 包装实现
     */
    private List<MethodElement> ifaceMethods;

}