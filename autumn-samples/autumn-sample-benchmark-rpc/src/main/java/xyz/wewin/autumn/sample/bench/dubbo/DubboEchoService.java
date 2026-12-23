package xyz.wewin.autumn.sample.bench.dubbo;

/**
 * Dubbo Echo 服务接口（与 thrift SomeService.echo(String) 同场景）。
 *
 * @author baoxin.zhao
 */
public interface DubboEchoService {

    String echo(String msg);
}