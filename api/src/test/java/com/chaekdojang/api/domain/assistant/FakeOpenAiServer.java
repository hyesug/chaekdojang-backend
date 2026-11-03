package com.chaekdojang.api.domain.assistant;

import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Function;

/**
 * 테스트용 가짜 OpenAI 서버. JDK 내장 HttpServer 라 새 라이브러리 없이 실제 HTTP·응답 버퍼·타임아웃을 거친다.
 * 받은 요청 본문과 Authorization 헤더를 남겨 무엇을 보냈는지 확인한다.
 */
final class FakeOpenAiServer implements AutoCloseable {

    record Reply(int status, String body, long delayMs) {
        static Reply ok(String body) { return new Reply(200, body, 0); }
    }

    private final HttpServer server;
    private final ExecutorService executor = Executors.newCachedThreadPool();
    private final List<String> requestBodies = new CopyOnWriteArrayList<>();
    private final List<String> authorizations = new CopyOnWriteArrayList<>();
    private volatile Function<String, Reply> handler = body -> Reply.ok("{}");

    FakeOpenAiServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            requestBodies.add(body);
            authorizations.add(exchange.getRequestHeaders().getFirst("Authorization"));
            Reply reply = handler.apply(body);
            try {
                if (reply.delayMs() > 0) Thread.sleep(reply.delayMs());
                byte[] bytes = reply.body().getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(reply.status(), bytes.length);
                exchange.getResponseBody().write(bytes);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } catch (IOException ignored) {
                // 타임아웃 테스트에서는 클라이언트가 먼저 연결을 끊는다
            } finally {
                exchange.close();
            }
        });
        server.setExecutor(executor);
        server.start();
    }

    String url(String path) {
        return "http://127.0.0.1:" + server.getAddress().getPort() + path;
    }

    void reply(Reply reply) { this.handler = body -> reply; }

    void handle(Function<String, Reply> handler) { this.handler = handler; }

    int requestCount() { return requestBodies.size(); }

    List<String> requestBodies() { return requestBodies; }

    String lastAuthorization() { return authorizations.get(authorizations.size() - 1); }

    @Override
    public void close() {
        server.stop(0);
        executor.shutdownNow();
    }
}
