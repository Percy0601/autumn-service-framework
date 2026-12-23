package xyz.wewin.autumn.sample.bench.grpc;

import io.grpc.Server;
import io.grpc.ServerBuilder;
import io.grpc.stub.StreamObserver;

/**
 * gRPC Echo 服务端（与 thrift SomeService.echo("hello") 同场景的字符串回显），供 benchmarker 横评使用。
 *
 * <p>用法：{@code java ... GrpcEchoServer --port 50051}，默认端口 50051。</p>
 *
 * @author baoxin.zhao
 */
public class GrpcEchoServer {

    public static void main(String[] args) throws Exception {
        int port = 50051;
        for (int i = 0; i < args.length; i++) {
            if ("--port".equals(args[i]) && i + 1 < args.length) {
                port = Integer.parseInt(args[++i]);
            }
        }
        Server server = ServerBuilder.forPort(port)
                .addService(new EchoGrpc.EchoImplBase() {
                    @Override
                    public void echo(EchoRequest request, StreamObserver<EchoResponse> responseObserver) {
                        responseObserver.onNext(EchoResponse.newBuilder().setMsg(request.getMsg()).build());
                        responseObserver.onCompleted();
                    }
                })
                .build()
                .start();
        System.out.println("grpc echo server started on port " + port);
        Runtime.getRuntime().addShutdownHook(new Thread(server::shutdownNow));
        server.awaitTermination();
    }
}