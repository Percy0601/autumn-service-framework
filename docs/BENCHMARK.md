# 协议性能压测报告

> 仓库：autumn-service-framework · 工具：`autumn-sample-benchmarker`
> - 第 2~6 节：thrift vs HTTP（2026-11-03，macOS i9-9750H/32G）
> - 第 7 节：**同场景 RPC 横评 autumn Thrift vs Dubbo 3.3.8 vs gRPC 1.86.0**（2026-12-23，Windows i7-12650H/48G）

## 1. 结论速览（thrift vs HTTP）

- **吞吐（QPS）**：thrift 约为 HTTP 的 **3.2x ~ 4.5x**，并发越高优势越明显（32 并发下 133,981 vs 29,791 ≈ 4.5x）。
- **延迟（p50）**：thrift 约为 HTTP 的 **1/3.5 ~ 1/4.9**（0.038ms vs 0.132ms 起，32 并发 0.211ms vs 1.035ms）。
- 全部 8 轮、每轮 50,000 次请求，成功率 100%（该次压测时 thrift 服务端 `provider.max-threads` 默认为 1，压测中显式调至 32 后无失败；当前版本该默认值已调整为 32，无需再手工配置）。
- 与 Dubbo / gRPC 的同场景横评见 [第 7 节](#7-同场景-rpc-横评autumn-thrift-vs-dubbo-338-vs-grpc-1860)。

## 2. 压测方法

| 项 | 说明 |
|---|---|
| 业务负载 | 对等服务：`echo("hello")` 字符串回显（thrift `SomeService.echo` vs HTTP `GET /echo?msg=hello`） |
| thrift 服务端 | autumn 框架 provider（`TThreadedSelectorServer` + `TFramedTransport` + `TBinaryProtocol` + `TMultiplexedProcessor`），端口 30880 |
| http 服务端 | Spring Cloud provider（Boot 3.5.6 / Tomcat 默认线程池），端口 8083 |
| 客户端 | 每线程独立长连接（thrift 独立 `TSocket`，http 独立 `HttpClient` keep-alive），连接全程复用，公平对比 |
| 协议细节 | thrift 走 framed + binary + multiplexed（服务名 `SomeService$Iface`），http 走 HTTP/1.1 + JSON 响应 |
| 计量 | 每轮先预热后计时；QPS = 请求数 / 墙钟时长；延迟分位基于单次调用耗时（ns）排序 |
| 硬件 | 本机 macOS（MacBook Pro A2141，i9-9750H/32G），loopback，Java 25.0.5 |

## 3. 压测结果（每轮 50,000 次请求，均 100% 成功）

| 协议 | 并发 | QPS | avg(ms) | p50(ms) | p95(ms) | p99(ms) | max(ms) |
|---|---|---|---|---|---|---|---|
| thrift | 1 | 19,710 | 0.050 | 0.038 | 0.110 | 0.179 | 8.146 |
| http | 1 | 6,212 | 0.160 | 0.132 | 0.313 | 0.461 | 4.128 |
| thrift | 8 | 102,297 | 0.074 | 0.066 | 0.132 | 0.191 | 3.114 |
| http | 8 | 26,868 | 0.294 | 0.275 | 0.429 | 0.575 | 6.582 |
| thrift | 16 | 120,873 | 0.116 | 0.105 | 0.195 | 0.256 | 2.005 |
| http | 16 | 34,977 | 0.453 | 0.434 | 0.644 | 0.826 | 6.152 |
| thrift | 32 | 133,981 | 0.220 | 0.211 | 0.330 | 0.405 | 2.153 |
| http | 32 | 29,791 | 1.067 | 1.035 | 1.380 | 1.830 | 12.243 |

**提速倍数（thrift / http）**

| 并发 | QPS 倍数 | p50 提速 |
|---|---|---|
| 1 | 3.17x | 3.47x |
| 8 | 3.81x | 4.17x |
| 16 | 3.46x | 4.13x |
| 32 | 4.50x | 4.91x |

## 4. 观察与结论

1. **协议开销是主要差异来源**：thrift 二进制协议 + 固定帧头、无 HTTP 头/解析开销；HTTP 每次请求需组装与解析请求行/首部、状态行，且响应为 JSON 文本。echo 这种小负载下协议开销占比被放大，thrift 优势最明显。
2. **并发扩展性**：thrift 从 1 线程到 32 线程 QPS 提升约 6.8x，HTTP 仅提升约 4.8x，thrift 服务端（selector 模型）在高并发下更能压出吞吐。
3. **latency 稳定性**：thrift 的 p99 始终低于 0.5ms（32 并发 0.405ms），http 在 32 并发时 p99 达 1.83ms；thrift 长尾更小。
4. **服务端线程池配置（历史记录）**：该次压测时 autumn 框架 `provider.max-threads` 默认 **1**，32 并发出现约 44% 失败（服务端线程池饱和）。**当前版本默认值已调整为 32**（`min-threads=8`、`max-threads=32`、`thread-queue-size=10`），32 并发默认配置即可 100% 成功；并发更高或方法更长时仍需按实测调大（如 `autumn.provider.max-threads=128`），见 USER_GUIDE FAQ Q9。

## 5. 复现方式

```bash
# 0) 项目根目录构建一次（产出 target/*-exec.jar）
mvn -DskipTests clean install

# 1) 启动 thrift provider（30880 thrift / 8080 http 控制面）
./scripts/run-boot.sh autumn-sample-boot-provider

# 2) 启动 http provider（8083）
./scripts/run-boot.sh autumn-spring-cloud-examples-provider

# 3) 运行 benchmarker（输出表格 + /tmp/benchmark_result.txt）
cd autumn-samples/autumn-sample-benchmarker
mvn package -DskipTests
mvn dependency:build-classpath -Dmdep.outputFile=/tmp/bm_cp.txt
java -cp "target/autumn-sample-benchmarker.jar:$(cat /tmp/bm_cp.txt)" \
  xyz.wewin.autumn.sample.benchmarker.BenchmarkRunner \
  --thrift-host 127.0.0.1 --thrift-port 30880 \
  --http-url "http://127.0.0.1:8083/echo?msg=hello" \
  --threads 1,8,16,32 --requests 50000
```

## 6. 局限与后续

- 本测试为**单机 loopback**、**小 payload（echo 字符串）**场景，代表协议本身开销差异；复杂对象/大 payload/跨机网络环境下，序列化成本与网络 RTT 占比会变化，需另行对比（如 `addUser`/`findUserByIds` 方法）。
- HTTP 侧未启用 HTTP/2、未开启连接复用优化之外的任何调优；thrift 侧未调整 selector 线程数等。
- 若需更精细结论，可增加：大对象方法对比、远程主机对比、HTTP/2 对比、不同序列化协议（TCompactProtocol）对比。

## 7. 同场景 RPC 横评：autumn Thrift vs Dubbo 3.3.8 vs gRPC 1.86.0

> 生成时间：2026-12-23 · 硬件：Windows，Intel i7-12650H（10 核 16 线程）/ 48G，loopback
> 运行时：Oracle GraalVM 25.4.4.1.1（JDK 25，HotSpot 模式）· 三端服务端与压测客户端均将日志级别设为 WARN

### 7.1 场景与口径

- **业务负载**：与第 2 节相同的字符串回显 `echo("hello")`，无业务逻辑、无 DB。
- **三个服务端（同机不同端口，各自独立 JVM）**：
  | 协议 | 实现 | 服务端配置 |
  | --- | --- | --- |
  | thrift | autumn 1.2.0-SNAPSHOT + libthrift 0.25.0（`TThreadedSelectorServer` + framed + binary + multiplexed） | 默认：`min-threads=8 / max-threads=32 / thread-queue-size=10`；调优：`min-threads=64 / max-threads=64 / thread-queue-size=512` |
  | dubbo | Apache Dubbo **3.3.8**（dubbo 协议，无注册中心直连，默认序列化 hessian2） | 默认（服务端线程池 fixed 200） |
  | grpc | gRPC Java **1.86.0**（netty-shaded，`ServerBuilder` 默认） + protobuf-java 3.25.9 | 默认 |
- **三个客户端（同一个 `BenchmarkRunner` JVM，逐协议串行执行）**：
  - thrift：每线程独立 `TSocket`（与第 2 节一致），32 并发 = 32 条连接；
  - dubbo：所有线程共享一个 `ReferenceConfig`（`retries=0`、`timeout=3s`），即 Dubbo 惯用的客户端共享连接池用法；
  - gRPC：所有线程共享一个 `ManagedChannel` + blocking stub（HTTP/2 多路复用，惯用法）。
- 每协议预热 200 次，每轮 30,000 次请求，并发 1 / 8 / 16 / 32；吞吐按墙钟耗时计算，**成功 QPS = 成功请求数 / 墙钟耗时**（失败请求立即返回会让总 QPS 虚高，故以成功 QPS 为准）。
- 服务端实现见新增示例模块 `autumn-samples/autumn-sample-benchmark-rpc`（`DubboEchoServer`、`GrpcEchoServer`、`echo.proto`）。

### 7.2 结果一：各框架默认配置

| 协议 | 并发 | 成功率 | 成功 QPS | p50(ms) | p95(ms) | p99(ms) |
| --- | --- | --- | --- | --- | --- | --- |
| thrift | 1 | 100.00% | 8,543 | 0.073 | 0.220 | 0.396 |
| dubbo | 1 | 100.00% | 2,392 | 0.193 | 0.913 | 2.483 |
| grpc | 1 | 100.00% | 2,414 | 0.203 | 0.909 | 2.833 |
| thrift | 8 | 100.00% | 32,144 | 0.141 | 0.570 | 2.552 |
| dubbo | 8 | 100.00% | 9,625 | 0.326 | 2.706 | 8.414 |
| grpc | 8 | 100.00% | 6,309 | 0.418 | 4.465 | 13.934 |
| thrift | 16 | 74.27% | 10,837 | 0.239 | 1.712 | 15.459 |
| dubbo | 16 | 100.00% | 16,209 | 0.526 | 2.872 | 7.098 |
| grpc | 16 | 100.00% | 12,711 | 0.846 | 4.146 | 7.720 |
| thrift | 32 | 32.46% | 9,123 | 0.182 | 3.048 | 22.645 |
| dubbo | 32 | 100.00% | 27,323 | 0.704 | 2.693 | 8.265 |
| grpc | 32 | 100.00% | 18,703 | 1.528 | 3.192 | 4.446 |

### 7.3 结果二：thrift 调大 Worker 线程池（`min=64 / max=64 / queue=512`）

| 协议 | 并发 | 成功率 | 成功 QPS | p50(ms) | p95(ms) | p99(ms) |
| --- | --- | --- | --- | --- | --- | --- |
| thrift(调优) | 1 | 100.00% | 6,750 | 0.079 | 0.270 | 0.843 |
| thrift(调优) | 8 | 100.00% | 30,834 | 0.132 | 0.589 | 2.583 |
| thrift(调优) | 16 | 100.00% | 46,834 | 0.212 | 0.770 | 2.059 |
| thrift(调优) | 32 | 100.00% | 29,231 | 0.607 | 2.911 | 6.295 |

### 7.4 观察与结论

1. **低并发（1 ~ 8 线程）thrift 明显领先**：1 线程 8,543 vs dubbo 2,392 / grpc 2,414（约 3.5 倍），8 线程 32,144 vs 9,625 / 6,309（约 3.3 / 5.1 倍）；p50 也最低（0.07~0.14ms vs 0.19~0.42ms）。原因是 thrift 二进制 framed 协议无 HTTP/2 帧与流状态机开销、静态生成客户端、每线程独立连接无额外线程切换；dubbo / grpc 的客户端调用都经过共享连接 + 事件循环/线程池调度。
2. **thrift 默认线程池是短板**：`thread-queue-size` 默认 `10`、`max-threads` 默认 `32`，16 并发成功率降到 74%，32 并发只剩 32%（服务端日志为 `RejectedExecutionException`，线程池拒绝）。dubbo（默认 200 线程）/ gRPC（默认缓存线程池）在 32 并发下仍 100% 成功。
3. **调好参数后 thrift 仍是本场景吞吐最高**：`min=64 / max=64 / queue=512` 后 100% 成功，16 并发达到全表最高的 **46,834 QPS**（p50 0.212ms），32 并发 29,231 QPS（约为 dubbo 27,323 的 1.07 倍、gRPC 18,703 的 1.56 倍）。
4. **给使用者的建议**：并发 ≤ 8 左右的轻负载，默认配置即可；并发上来或方法耗时较长时，务必按 [USER_GUIDE FAQ Q9](USER_GUIDE.md#11-常见问题) 调大 `autumn.provider.min-threads / max-threads / thread-queue-size`（队列不要留 10 这种小值），否则吞吐不是被协议限制而是被线程池拒绝拖垮。
5. **口径局限**：单机 loopback，三个服务端与压测客户端 4 个 JVM 共享同一块 CPU 与同一台机器，数值用于框架间相对量级参考，不是实验室级对比；仅测了小 payload 的 echo，复杂对象 / 大 payload / 跨机 RTT 场景的结论可能不同。Dubbo 未开启 native、序列化未专门调优（默认 hessian2），gRPC 使用 protobuf 默认配置。

### 7.5 复现方式

```bash
# 0) 构建（新增模块 autumn-sample-benchmark-rpc：Dubbo / gRPC Echo 服务端 + 客户端依赖）
mvn -DskipTests clean install

# 1) 启动 thrift 服务端（autumn boot provider，multicast 自注册，默认线程池）
java -jar autumn-samples/autumn-sample-boot-provider/target/autumn-sample-boot-provider-1.2.0-SNAPSHOT-exec.jar \
  --autumn.registry-type=multicast --autumn.provider.port=30880 --server.port=18080 --logging.level.root=WARN
# 调优版本把端口改 30881，并追加：
#   --autumn.provider.min-threads=64 --autumn.provider.max-threads=64 --autumn.provider.thread-queue-size=512

# 2) 生成 benchmarker 依赖 classpath，启动 Dubbo / gRPC 服务端
mvn -q -pl autumn-samples/autumn-sample-benchmarker dependency:build-classpath -Dmdep.outputFile=target/cp.txt
CP="autumn-samples/autumn-sample-benchmark-rpc/target/autumn-sample-benchmark-rpc-1.2.0-SNAPSHOT.jar;$(cat autumn-samples/autumn-sample-benchmarker/target/cp.txt)"
java -cp "$CP" xyz.wewin.autumn.sample.bench.dubbo.DubboEchoServer --port 20880
java -cp "$CP" xyz.wewin.autumn.sample.bench.grpc.GrpcEchoServer --port 50051

# 3) 跑横评（Windows 下 classpath 分隔符为 ;；需给客户端 JVM 指定 logback WARN 配置，
#    否则 benchmark-rpc 引入的 logback 默认 DEBUG 会刷出海量日志并拖慢压测）
java -Dlogback.configurationFile=logback-warn.xml \
  -cp "autumn-samples/autumn-sample-benchmarker/target/classes;$CP" \
  xyz.wewin.autumn.sample.benchmarker.BenchmarkRunner \
  --protos thrift,dubbo,grpc --threads 1,8,16,32 --requests 30000
```
