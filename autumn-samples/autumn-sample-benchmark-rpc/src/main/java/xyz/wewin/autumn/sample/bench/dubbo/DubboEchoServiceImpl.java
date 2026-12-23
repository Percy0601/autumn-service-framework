package xyz.wewin.autumn.sample.bench.dubbo;

/**
 * Dubbo Echo 服务端实现。
 *
 * @author baoxin.zhao
 */
public class DubboEchoServiceImpl implements DubboEchoService {

    @Override
    public String echo(String msg) {
        return msg;
    }
}