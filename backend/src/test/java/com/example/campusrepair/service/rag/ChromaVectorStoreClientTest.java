package com.example.campusrepair.service.rag;

import com.example.campusrepair.config.ChromaProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.web.client.RestTemplateBuilder;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ChromaVectorStoreClientTest {

    private static final String COLLECTION_ID = "7e4f2817-3f60-44ac-84c6-73c5b5e3a8b1";
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final AtomicBoolean collectionExists = new AtomicBoolean();
    private final java.util.concurrent.atomic.AtomicInteger collectionDimension =
            new java.util.concurrent.atomic.AtomicInteger(2);
    private final AtomicReference<Map<String, Object>> createRequest = new AtomicReference<>();
    private final AtomicReference<Map<String, Object>> deleteRequest = new AtomicReference<>();
    private HttpServer server;
    private ChromaVectorStoreClient client;

    @BeforeEach
    void setUp() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", this::handleRequest);
        server.start();

        ChromaProperties properties = new ChromaProperties();
        properties.setEnabled(true);
        properties.setBaseUrl("http://127.0.0.1:" + server.getAddress().getPort());
        properties.setDimension(2);
        client = new ChromaVectorStoreClient(properties, new RestTemplateBuilder());
    }

    @AfterEach
    void tearDown() {
        if (server != null) server.stop(0);
    }

    @Test
    void createsCosineCollectionAndConvertsChromaDistanceToSimilarity() {
        assertTrue(client.ensureCollection());
        assertEquals("cosine", ((Map<?, ?>) createRequest.get().get("metadata")).get("hnsw:space"));

        List<ChromaVectorStoreClient.QueryHit> hits = client.query(new float[]{0.1f, 0.2f}, 3);

        assertEquals(1, hits.size());
        assertEquals(12L, hits.get(0).knowledgeId());
        assertEquals(0.8, hits.get(0).score(), 0.000001);
    }

    @Test
    void listsExistingIdsAndDeletesStaleIds() {
        collectionExists.set(true);

        assertTrue(client.ensureCollection());
        assertEquals(List.of("kb:12"), client.existingIds().orElseThrow().stream().toList());
        assertTrue(client.deleteIds(List.of("kb:12")));
        assertEquals(List.of("kb:12"), deleteRequest.get().get("ids"));
    }

    @Test
    void rejectsCollectionWhoseDimensionDiffersFromConfiguration() {
        collectionExists.set(true);
        collectionDimension.set(3);

        assertFalse(client.ensureCollection());
        assertTrue(client.query(new float[]{0.1f, 0.2f}, 3).isEmpty());
    }

    @Test
    void rejectsQueryEmbeddingWithUnexpectedDimension() {
        collectionExists.set(true);

        assertTrue(client.ensureCollection());
        assertTrue(client.query(new float[]{0.1f, 0.2f, 0.3f}, 3).isEmpty());
    }

    private void handleRequest(HttpExchange exchange) throws IOException {
        String path = exchange.getRequestURI().getPath();
        String method = exchange.getRequestMethod();
        if ("GET".equals(method) && path.endsWith("/collections/campus_knowledge")) {
            if (!collectionExists.get()) {
                respond(exchange, 400,
                        "{\"error\":\"InvalidCollection\",\"message\":\"Collection does not exist\"}");
            } else {
                respond(exchange, 200, "{\"id\":\"" + COLLECTION_ID
                        + "\",\"dimension\":" + collectionDimension.get()
                        + ",\"metadata\":{\"hnsw:space\":\"cosine\"}}");
            }
            return;
        }
        Map<String, Object> body = readBody(exchange);
        if ("POST".equals(method) && path.endsWith("/collections")) {
            createRequest.set(body);
            collectionExists.set(true);
            respond(exchange, 201, "{\"id\":\"" + COLLECTION_ID
                    + "\",\"dimension\":" + collectionDimension.get()
                    + ",\"metadata\":{\"hnsw:space\":\"cosine\"}}");
        } else if ("POST".equals(method) && path.endsWith("/collections/" + COLLECTION_ID + "/query")) {
            respond(exchange, 200, "{\"ids\":[[\"kb:12\"]],\"distances\":[[0.2]]}");
        } else if ("POST".equals(method) && path.endsWith("/collections/" + COLLECTION_ID + "/get")) {
            respond(exchange, 200, "{\"ids\":[\"kb:12\"]}");
        } else if ("POST".equals(method) && path.endsWith("/collections/" + COLLECTION_ID + "/delete")) {
            deleteRequest.set(body);
            respond(exchange, 200, "{}");
        } else {
            respond(exchange, 404, "{}");
        }
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> readBody(HttpExchange exchange) throws IOException {
        byte[] bytes = exchange.getRequestBody().readAllBytes();
        if (bytes.length == 0) return Map.of();
        return objectMapper.readValue(bytes, Map.class);
    }

    private void respond(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
        exchange.close();
    }
}
