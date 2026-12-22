package xyz.wewin.autumn.api.extension.spi;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/** 测试过滤器共享的事件时间线，用于断言跨 SPI / 编程式注册过滤器的执行顺序。 */
public final class FilterEvents {

    public static final List<String> TIMELINE = new CopyOnWriteArrayList<>();

    private FilterEvents() {
    }
}