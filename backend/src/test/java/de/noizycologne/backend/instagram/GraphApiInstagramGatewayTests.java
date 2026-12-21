package de.noizycologne.backend.instagram;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import de.noizycologne.backend.instagram.gateway.GraphApiInstagramGateway;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.RestClient;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Objects;
import java.util.concurrent.ConcurrentLinkedQueue;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GraphApiInstagramGatewayTests {
    private static final InstagramAccount ACCOUNT = new InstagramAccount("101");
    private static final String LINK = "https://www.instagram.com/p/test-post/";

    private final ConcurrentLinkedQueue<Response> responses = new ConcurrentLinkedQueue<>();
    private final ConcurrentLinkedQueue<Request> requests = new ConcurrentLinkedQueue<>();
    private HttpServer server;
    private GraphApiInstagramGateway gateway;

    @BeforeEach
    void startStub() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", this::handle);
        server.start();
        gateway = new GraphApiInstagramGateway(RestClient.builder(),
                "http://127.0.0.1:" + server.getAddress().getPort() + "/v27.0",
                "fixture-token", Duration.ofSeconds(2), Duration.ofSeconds(2));
    }

    @AfterEach
    void stopStub() {
        server.stop(0);
    }

    @Test
    void photoFlowUsesGraphPayloadsAndLooksUpPermalinkByMediaId() {
        respond(200, """
                {"id":"201"}
                """);
        respond(200, """
                {"id":"201","status_code":"FINISHED","status":"Finished: Media has been uploaded."}
                """);
        respond(200, """
                {"id":"301"}
                """);
        respond(200, """
                {"id":"301","permalink":"https://www.instagram.com/p/test-post/"}
                """);

        MediaContainerResult container = gateway.createPhotoContainer(ACCOUNT,
                URI.create("https://example.test/test-flyer.jpg"), "Foto-Test & Köln");
        assertEquals("201", container.containerId());
        assertEquals(ContainerStatus.FINISHED, gateway.fetchContainerStatus(ACCOUNT, container.containerId()));
        assertEquals(new PublishResult("301", LINK), gateway.publishContainer(ACCOUNT, container.containerId()));

        Request photo = assertRequest("POST", "/v27.0/101/media");
        assertTrue(photo.body().contains("image_url=https%3A%2F%2Fexample.test%2Ftest-flyer.jpg"));
        assertTrue(photo.body().contains("caption=Foto-Test+%26+K%C3%B6ln"));
        assertFalse(photo.body().contains("media_type"));
        assertFalse(photo.body().contains("access_token"));
        assertRequest("GET", "/v27.0/201?fields=status_code");
        Request publish = assertRequest("POST", "/v27.0/101/media_publish");
        assertEquals("creation_id=201", publish.body());
        assertRequest("GET", "/v27.0/301?fields=id,permalink,caption");
        assertTrue(requests.isEmpty());
        assertTrue(responses.isEmpty());
    }

    @Test
    void failedLinkLookupKeepsKnownPublicationAndDoesNotRepeatWrite() {
        respond(200, """
                {"id":"301"}
                """);
        respond(503, "{}");

        assertEquals(new PublishResult("301", null), gateway.publishContainer(ACCOUNT, "201"));
        assertRequest("POST", "/v27.0/101/media_publish");
        assertRequest("GET", "/v27.0/301?fields=id,permalink,caption");
        assertTrue(requests.isEmpty());
    }

    @Test
    void graphErrorAndAlreadyPublishedAreNotReadyForPublish() {
        respond(200, """
                {"status_code":"ERROR"}
                """);
        respond(200, """
                {"status_code":"PUBLISHED"}
                """);

        assertEquals(ContainerStatus.FAILED, gateway.fetchContainerStatus(ACCOUNT, "201"));
        assertEquals(ContainerStatus.PUBLISHED, gateway.fetchContainerStatus(ACCOUNT, "201"));
        assertFalse(ContainerStatus.PUBLISHED.readyForPublish());
        assertRequest("GET", "/v27.0/201?fields=status_code");
        assertRequest("GET", "/v27.0/201?fields=status_code");
        assertTrue(requests.isEmpty());
    }

    private Request assertRequest(String method, String target) {
        Request request = Objects.requireNonNull(requests.poll(), "missing " + method + " " + target);
        assertEquals(method, request.method());
        assertEquals(target, request.target());
        assertEquals("Bearer fixture-token", request.authorization());
        return request;
    }

    private void respond(int status, String body) {
        responses.add(new Response(status, body));
    }

    private void handle(HttpExchange exchange) throws IOException {
        try (exchange) {
            requests.add(new Request(exchange.getRequestMethod(), exchange.getRequestURI().toString(),
                    exchange.getRequestHeaders().getFirst("Authorization"),
                    new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8)));
            @Nullable Response queued = responses.poll();
            Response response = queued == null ? new Response(500, "{}") : queued;
            byte[] body = response.body().getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(response.status(), body.length);
            exchange.getResponseBody().write(body);
        }
    }

    private record Request(String method, String target, @Nullable String authorization, String body) { }
    private record Response(int status, String body) { }
}
