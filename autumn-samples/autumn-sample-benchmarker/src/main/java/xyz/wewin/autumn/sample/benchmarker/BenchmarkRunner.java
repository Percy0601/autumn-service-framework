package xyz.wewin.autumn.sample.benchmarker;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import org.apache.thrift.TException;
import org.apache.thrift.protocol.TBinaryProtocol;
import org.apache.thrift.protocol.TMultiplexedProtocol;
import org.apache.thrift.protocol.TProtocol;
import org.apache.thrift.transport.layered.TFramedTransport;
import org.apache.thrift.transport.TSocket;
import org.apache.thrift.transport.TTransport;
import org.apache.thrift.transport.TTransportException;

import io.grpc.ManagedChannel;
import io.grpc.ManagedChannelBuilder;
import org.apache.dubbo.config.ReferenceConfig;

import xyz.wewin.autumn.sample.api.SomeService;
import xyz.wewin.autumn.sample.bench.dubbo.DubboEchoService;
import xyz.wewin.autumn.sample.bench.grpc.EchoGrpc;
import xyz.wewin.autumn.sample.bench.grpc.EchoRequest;

/**
 * thrift vs http / dubbo / grpc 协议对比压测工具。
 *
 * 用法:
 *   java -jar autumn-sample-benchmarker.jar \
 *        --thrift-host 127.0.0.1 --thrift-port 30880 \
 *        --http-url http://127.0.0.1:8083/echo?msg=hello \
 *        --dubbo-url dubbo://127.0.0.1:20880 --grpc-target 127.0.0.1:50051 \
 *        --protos thrift,dubbo,grpc --threads 1,8,16,32 --requests 20000
 *
 * 口径:
 *   - thrift / http 每个线程持有独立连接, 全程复用;
 *   - dubbo 所有线程共享一个 ReferenceConfig(客户端共享连接池), grpc 共享一个 Channel(HTTP/2 多路复用), 均为各自惯用用法;
 *   - 每轮先预热 200 次 + 基准测试器统计期间不计预热;
 *   - 吞吐 = 请求总数 / 墙钟耗时; 延迟分位基于单次调用耗时(纳秒)排序。
 */
public class BenchmarkRunner {

    private static final String THRIFT_METHOD = "echo(\"hello\")";
    /** 压测客户端也必须带超时，避免服务端未就绪时卡在建连或读响应上 */
    private static final int THRIFT_CONNECT_TIMEOUT_MILLIS = 1000;
    private static final int THRIFT_SOCKET_TIMEOUT_MILLIS = 3000;

    public static void main(String[] args) throws Exception {
        String thriftHost = "127.0.0.1";
        int thriftPort = 30880;
        String httpUrl = "http://127.0.0.1:8083/echo?msg=hello";
        String dubboUrl = "dubbo://127.0.0.1:20880";
        String grpcTarget = "127.0.0.1:50051";
        String protosArg = "thrift,http";
        List<Integer> threads = Arrays.asList(1, 8, 16, 32);
        int requests = 20000;

        for (int i = 0; i < args.length; i++) {
            switch (args[i]) {
                case "--thrift-host" -> thriftHost = args[++i];
                case "--thrift-port" -> thriftPort = Integer.parseInt(args[++i]);
                case "--http-url" -> httpUrl = args[++i];
                case "--dubbo-url" -> dubboUrl = args[++i];
                case "--grpc-target" -> grpcTarget = args[++i];
                case "--protos" -> protosArg = args[++i];
                case "--threads" -> threads = parseThreads(args[++i]);
                case "--requests" -> requests = Integer.parseInt(args[++i]);
                default -> throw new IllegalArgumentException("unknown arg: " + args[i]);
            }
        }
        List<String> protos = new ArrayList<>();
        for (String p : protosArg.split(",")) {
            if (!p.isBlank()) {
                protos.add(p.trim());
            }
        }

        System.out.println("== benchmark config ==");
        System.out.println("protos: " + protos);
        System.out.println("thrift: " + thriftHost + ":" + thriftPort + " -> " + THRIFT_METHOD);
        System.out.println("http  : " + httpUrl);
        System.out.println("dubbo : " + dubboUrl);
        System.out.println("grpc  : " + grpcTarget);
        System.out.println("threads=" + threads + ", requests/round=" + requests);

        // 单线程预热, 各协议 200 次, 确保连接与服务端 JIT 就绪
        System.out.println("== warmup ==");
        if (protos.contains("thrift")) {
            warmupThrift(thriftHost, thriftPort, 200);
        }
        if (protos.contains("http")) {
            warmupHttp(httpUrl, 200);
        }
        DubboEchoService dubboEcho = null;
        if (protos.contains("dubbo")) {
            dubboEcho = openDubboClient(dubboUrl);
            warmupDubbo(dubboEcho, 200);
        }
        ManagedChannel grpcChannel = null;
        EchoGrpc.EchoBlockingStub grpcStub = null;
        if (protos.contains("grpc")) {
            int sep = grpcTarget.lastIndexOf(':');
            grpcChannel = ManagedChannelBuilder.forAddress(
                            grpcTarget.substring(0, sep), Integer.parseInt(grpcTarget.substring(sep + 1)))
                    .usePlaintext()
                    .build();
            grpcStub = EchoGrpc.newBlockingStub(grpcChannel);
            warmupGrpc(grpcStub, 200);
        }

        final DubboEchoService dubboClient = dubboEcho;
        final EchoGrpc.EchoBlockingStub grpcClient = grpcStub;
        final EchoRequest grpcRequest = EchoRequest.newBuilder().setMsg("hello").build();

        List<String> header = Arrays.asList(
                "协议", "并发", "总请求", "成功率", "QPS", "成功QPS", "avg(ms)", "p50(ms)", "p95(ms)", "p99(ms)", "max(ms)");
        List<List<String>> rows = new ArrayList<>();
        java.util.Map<String, List<Result>> results = new java.util.LinkedHashMap<>();
        for (String proto : protos) {
            results.put(proto, new ArrayList<>());
        }

        for (int t : threads) {
            for (String proto : protos) {
                Result r = switch (proto) {
                    case "thrift" -> runThrift(thriftHost, thriftPort, t, requests);
                    case "http" -> runHttp(httpUrl, t, requests);
                    case "dubbo" -> runGeneric(t, requests, () -> () -> dubboClient.echo("hello"));
                    case "grpc" -> runGeneric(t, requests, () -> () -> grpcClient.echo(grpcRequest));
                    default -> throw new IllegalArgumentException("unknown proto: " + proto);
                };
                results.get(proto).add(r);
                rows.add(r.toRow(proto, t, requests));
            }
        }
        if (grpcChannel != null) {
            grpcChannel.shutdownNow();
        }

        System.out.println();
        System.out.println("== results ==");
        printTable(header, rows);

        StringBuilder sb = new StringBuilder();
        sb.append(printTableToString(header, rows));
        String baseline = protos.get(0);
        sb.append("\n\nsummary (相对 ").append(baseline).append("):\n");
        for (int i = 0; i < threads.size(); i++) {
            Result base = results.get(baseline).get(i);
            for (String proto : protos) {
                Result r = results.get(proto).get(i);
                sb.append(String.format(
                        "threads=%s: %-6s QPS %6.0f (成功 %6.0f), p50 %.3fms, p99 %.3fms, success %.2f%%; vs %s 成功QPS %.2fx%n",
                        threads.get(i), proto, r.qps, r.successQps, r.p50Ms, r.p99Ms,
                        (r.total - r.errors) * 100.0 / r.total, baseline, r.successQps / base.successQps));
            }
        }
        String report = sb.toString();
        System.out.println(report);

        try {
            java.nio.file.Files.writeString(java.nio.file.Path.of("benchmark_result.txt"), report);
            System.out.println("report written to benchmark_result.txt");
        } catch (IOException e) {
            System.err.println("skip writing result file: " + e.getMessage());
        }
        // Dubbo 客户端会留下非守护线程，正常退出避免进程挂住
        System.exit(0);
    }

    // ---------- dubbo / grpc ----------

    private interface Rpc {
        void call() throws Exception;
    }

    /** 所有线程共享一个 ReferenceConfig：Dubbo 的调用模型即客户端共享连接池（单连接多路复用）。 */
    private static DubboEchoService openDubboClient(String url) {
        String directUrl = url;
        int schemeEnd = url.indexOf("://");
        String rest = schemeEnd >= 0 ? url.substring(schemeEnd + 3) : url;
        if (!rest.contains("/")) {
            directUrl = url + "/" + DubboEchoService.class.getName();
        }
        ReferenceConfig<DubboEchoService> ref = new ReferenceConfig<>();
        ref.setInterface(DubboEchoService.class);
        ref.setUrl(directUrl);
        ref.setCheck(false);
        ref.setTimeout(3000);
        ref.setRetries(0);
        return ref.get();
    }

    private static void warmupDubbo(DubboEchoService echo, int count) {
        try {
            for (int i = 0; i < count; i++) {
                echo.echo("hello");
            }
        } catch (Exception e) {
            System.err.println("dubbo warmup failed: " + e.getMessage());
        }
    }

    private static void warmupGrpc(EchoGrpc.EchoBlockingStub stub, int count) {
        try {
            EchoRequest request = EchoRequest.newBuilder().setMsg("hello").build();
            for (int i = 0; i < count; i++) {
                stub.echo(request);
            }
        } catch (Exception e) {
            System.err.println("grpc warmup failed: " + e.getMessage());
        }
    }

    /** 与 runThrift 同口径：每线程一个连接/句柄由 perThread 提供，就绪后同时开跑，统计墙钟耗时与单次延迟。 */
    private static Result runGeneric(int threads, int totalRequests,
                                     java.util.function.Supplier<Rpc> perThread) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch go = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(threads);
        List<long[]> latencies = Collections.synchronizedList(new ArrayList<>());
        AtomicLong errors = new AtomicLong();
        int perThreadRequests = totalRequests / threads;

        for (int i = 0; i < threads; i++) {
            pool.submit(() -> {
                try {
                    Rpc rpc = perThread.get();
                    ready.countDown();
                    go.await();
                    for (int n = 0; n < perThreadRequests; n++) {
                        long t0 = System.nanoTime();
                        try {
                            rpc.call();
                            latencies.add(new long[]{System.nanoTime() - t0});
                        } catch (Exception e) {
                            errors.incrementAndGet();
                        }
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    errors.incrementAndGet();
                } catch (Exception e) {
                    errors.incrementAndGet();
                } finally {
                    done.countDown();
                }
            });
        }
        ready.await();
        long wallStart = System.nanoTime();
        go.countDown();
        done.await();
        long wallNanos = System.nanoTime() - wallStart;
        pool.shutdown();
        pool.awaitTermination(30, TimeUnit.SECONDS);
        return new Result(totalRequests, errors.get(), wallNanos, latencies);
    }

    // ---------- thrift ----------

    private static Result runThrift(String host, int port, int threads, int totalRequests) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch go = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(threads);
        List<long[]> latencies = Collections.synchronizedList(new ArrayList<>());
        AtomicLong errors = new AtomicLong();
        int perThread = totalRequests / threads;

        long startRef = System.nanoTime();
        for (int i = 0; i < threads; i++) {
            pool.submit(() -> {
                // 服务端为 TThreadedSelectorServer + TMultiplexedProcessor + TFramedTransport + TBinaryProtocol，
                // 客户端需一致（TMultiplexedProtocol 的 serviceName 为注册名:接口全限定名）
                try (TTransport transport = openThriftTransport(host, port)) {
                    TMultiplexedProtocol protocol = new TMultiplexedProtocol(
                            new TBinaryProtocol(transport), "xyz.wewin.autumn.sample.api.SomeService$Iface");
                    SomeService.Client client = new SomeService.Client(protocol);
                    ready.countDown();
                    go.await();
                    for (int n = 0; n < perThread; n++) {
                        long t0 = System.nanoTime();
                        try {
                            client.echo("hello");
                            latencies.add(new long[]{System.nanoTime() - t0});
                        } catch (TException e) {
                            errors.incrementAndGet();
                        }
                    }
                } catch (Exception e) {
                    errors.incrementAndGet();
                } finally {
                    done.countDown();
                }
            });
        }
        ready.await();
        long wallStart = System.nanoTime();
        go.countDown();
        done.await();
        long wallNanos = System.nanoTime() - wallStart;
        pool.shutdown();
        pool.awaitTermination(30, TimeUnit.SECONDS);
        return new Result(totalRequests, errors.get(), wallNanos, latencies);
    }

    private static void warmupThrift(String host, int port, int count) throws Exception {
        try (TTransport transport = openThriftTransport(host, port)) {
            TMultiplexedProtocol protocol = new TMultiplexedProtocol(
                    new TBinaryProtocol(transport), "xyz.wewin.autumn.sample.api.SomeService$Iface");
            SomeService.Client client = new SomeService.Client(protocol);
            for (int i = 0; i < count; i++) {
                client.echo("hello");
            }
        } catch (Exception e) {
            System.err.println("thrift warmup failed: " + e.getMessage());
        }
    }

    /**
     * 建连与读响应都设上限：服务端未启动时压测工具应当快速报错，而不是一直挂着。
     */
    private static TTransport openThriftTransport(String host, int port) throws TTransportException {
        TSocket socket = new TSocket(host, port);
        socket.setConnectTimeout(THRIFT_CONNECT_TIMEOUT_MILLIS);
        socket.setSocketTimeout(THRIFT_SOCKET_TIMEOUT_MILLIS);
        try {
            TTransport transport = new TFramedTransport(socket);
            transport.open();
            return transport;
        } catch (TTransportException e) {
            try {
                socket.close();
            } catch (Exception ignored) {
                // 建连失败清理
            }
            throw e;
        }
    }

    // ---------- http ----------

    private static Result runHttp(String url, int threads, int totalRequests) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch go = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(threads);
        List<long[]> latencies = Collections.synchronizedList(new ArrayList<>());
        AtomicLong errors = new AtomicLong();
        int perThread = totalRequests / threads;

        for (int i = 0; i < threads; i++) {
            pool.submit(() -> {
                HttpClient client = HttpClient.newBuilder()
                        .connectTimeout(Duration.ofSeconds(5))
                        .version(HttpClient.Version.HTTP_1_1)
                        .build();
                HttpRequest request = HttpRequest.newBuilder()
                        .uri(URI.create(url))
                        .GET()
                        .timeout(Duration.ofSeconds(10))
                        .build();
                ready.countDown();
                try {
                    go.await();
                    for (int n = 0; n < perThread; n++) {
                        long t0 = System.nanoTime();
                        try {
                            HttpResponse<String> resp = client.send(request, HttpResponse.BodyHandlers.ofString());
                            if (resp.statusCode() != 200) {
                                errors.incrementAndGet();
                            } else {
                                latencies.add(new long[]{System.nanoTime() - t0});
                            }
                        } catch (Exception e) {
                            errors.incrementAndGet();
                        }
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                } finally {
                    done.countDown();
                }
            });
        }
        ready.await();
        long wallStart = System.nanoTime();
        go.countDown();
        done.await();
        long wallNanos = System.nanoTime() - wallStart;
        pool.shutdown();
        pool.awaitTermination(30, TimeUnit.SECONDS);
        return new Result(totalRequests, errors.get(), wallNanos, latencies);
    }

    private static void warmupHttp(String url, int count) {
        try {
            HttpClient client = HttpClient.newHttpClient();
            HttpRequest request = HttpRequest.newBuilder().uri(URI.create(url)).GET().build();
            for (int i = 0; i < count; i++) {
                client.send(request, HttpResponse.BodyHandlers.ofString());
            }
        } catch (Exception e) {
            System.err.println("http warmup failed: " + e.getMessage());
        }
    }

    // ---------- stats ----------

    private static List<Integer> parseThreads(String s) {
        List<Integer> list = new ArrayList<>();
        for (String part : s.split(",")) {
            list.add(Integer.parseInt(part.trim()));
        }
        return list;
    }

    private static long percentile(List<long[]> sorted, double p) {
        if (sorted.isEmpty()) {
            return 0;
        }
        int idx = (int) Math.ceil(p / 100.0 * sorted.size()) - 1;
        return sorted.get(Math.max(0, Math.min(idx, sorted.size() - 1)))[0];
    }

    private static void printTable(List<String> header, List<List<String>> rows) {
        System.out.println(printTableToString(header, rows));
    }

    private static String printTableToString(List<String> header, List<List<String>> rows) {
        List<List<String>> all = new ArrayList<>();
        all.add(header);
        all.addAll(rows);
        int[] widths = new int[header.size()];
        for (List<String> row : all) {
            for (int i = 0; i < row.size(); i++) {
                widths[i] = Math.max(widths[i], row.get(i).length());
            }
        }
        StringBuilder sb = new StringBuilder();
        for (List<String> row : all) {
            StringBuilder line = new StringBuilder("| ");
            for (int i = 0; i < row.size(); i++) {
                line.append(String.format("%-" + widths[i] + "s", row.get(i))).append(" | ");
            }
            sb.append(line.toString().trim()).append('\n');
            if (row == header) {
                StringBuilder sep = new StringBuilder("|");
                for (int w : widths) {
                    sep.append("-".repeat(w + 2)).append("|");
                }
                sb.append(sep).append('\n');
            }
        }
        return sb.toString();
    }

    // ---------- result ----------

    private static final class Result {
        final long total;
        final long errors;
        final long wallNanos;
        final List<long[]> latencies;
        final double qps;
        /** 只统计成功请求的吞吐：失败请求立即返回会让总 QPS 虚高（如线程池拒绝）。 */
        final double successQps;
        final double avgMs;
        final double p50Ms;
        final double p95Ms;
        final double p99Ms;
        final double maxMs;

        Result(long total, long errors, long wallNanos, List<long[]> latencies) {
            this.total = total;
            this.errors = errors;
            this.wallNanos = wallNanos;
            this.latencies = latencies;
            this.qps = total / (wallNanos / 1_000_000_000.0);
            this.successQps = (total - errors) / (wallNanos / 1_000_000_000.0);
            double sum = 0;
            long max = 0;
            for (long[] l : latencies) {
                sum += l[0];
                max = Math.max(max, l[0]);
            }
            this.avgMs = latencies.isEmpty() ? 0 : sum / latencies.size() / 1_000_000.0;
            this.maxMs = max / 1_000_000.0;
            long[] sorted = latencies.stream().mapToLong(l -> l[0]).sorted().toArray();
            List<long[]> boxed = new ArrayList<>();
            for (long v : sorted) {
                boxed.add(new long[]{v});
            }
            this.p50Ms = percentile(boxed, 50) / 1_000_000.0;
            this.p95Ms = percentile(boxed, 95) / 1_000_000.0;
            this.p99Ms = percentile(boxed, 99) / 1_000_000.0;
        }

        List<String> toRow(String proto, int threads, int totalRequests) {
            return Arrays.asList(
                    proto,
                    String.valueOf(threads),
                    String.valueOf(totalRequests),
                    String.format("%.2f%%", (total - errors) * 100.0 / total),
                    String.format("%.0f", qps),
                    String.format("%.0f", successQps),
                    String.format("%.3f", avgMs),
                    String.format("%.3f", p50Ms),
                    String.format("%.3f", p95Ms),
                    String.format("%.3f", p99Ms),
                    String.format("%.3f", maxMs));
        }

        static Result fromRow(List<String> row) {
            double successRate = Double.parseDouble(row.get(3).replace("%", "")) / 100;
            long total = Long.parseLong(row.get(2));
            Result r = new Result(total, (long) (total * (1 - successRate)), 1, new ArrayList<>());
            return r;
        }
    }
}
