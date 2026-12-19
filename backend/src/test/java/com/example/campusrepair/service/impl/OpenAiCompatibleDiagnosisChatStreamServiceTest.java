package com.example.campusrepair.service.impl;

import com.example.campusrepair.repository.AiUsageLogRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.io.InputStream;
import java.net.InetSocketAddress;
import java.net.http.HttpClient;
import java.net.http.HttpConnectTimeoutException;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;

@ExtendWith(MockitoExtension.class)
class OpenAiCompatibleDiagnosisChatStreamServiceTest {

    @Mock
    private AiUsageLogRepository usageLogRepository;

    @Test
    void streamsDeepSeekFinalContentWithoutExposingReasoning() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        AtomicReference<String> requestBody = new AtomicReference<>();
        AtomicReference<String> authorization = new AtomicReference<>();
        server.createContext("/chat/completions", exchange -> {
            requestBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            authorization.set(exchange.getRequestHeaders().getFirst("Authorization"));
            byte[] response = ("data: {\"choices\":[{\"delta\":{\"reasoning_content\":\"隐藏推理\"}}]}\n\n"
                    + "data: {\"choices\":[{\"delta\":{\"content\":\"诊断结果\"}}]}\n\n"
                    + "data: [DONE]\n\n").getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "text/event-stream; charset=utf-8");
            exchange.sendResponseHeaders(200, response.length);
            exchange.getResponseBody().write(response);
            exchange.close();
        });
        server.start();
        try {
            String baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
            OpenAiCompatibleDiagnosisChatStreamService service =
                    new OpenAiCompatibleDiagnosisChatStreamService(
                            "deepseek", "", "", "", "test-deepseek-key",
                            "deepseek-flash", baseUrl, usageLogRepository);
            StringBuilder output = new StringBuilder();

            service.streamChat("system", "question", output::append, () -> false);

            JsonNode sent = new ObjectMapper().readTree(requestBody.get());
            assertEquals("Bearer test-deepseek-key", authorization.get());
            assertEquals("deepseek-flash", sent.path("model").asText());
            assertTrue(sent.path("stream").asBoolean());
            assertEquals("disabled", sent.path("thinking").path("type").asText());
            assertEquals("诊断结果", output.toString());
            assertFalse(output.toString().contains("隐藏推理"));
        } finally {
            server.stop(0);
        }
    }

    @Test
    void selectedDeepSeekProviderRequiresItsOwnApiKey() {
        OpenAiCompatibleDiagnosisChatStreamService service =
                new OpenAiCompatibleDiagnosisChatStreamService(
                        "deepseek", "", "", "", "", "deepseek-flash",
                        "https://api.deepseek.com", usageLogRepository);

        IllegalStateException error = assertThrows(IllegalStateException.class,
                () -> service.streamChat("system", "question", ignored -> {}, () -> false));

        assertTrue(error.getMessage().contains("DeepSeek API key 未配置"));
    }

    @Test
    void retriesConnectionTimeoutBeforeReceivingAnyTokens() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        AtomicInteger requests = new AtomicInteger();
        server.createContext("/chat/completions", exchange -> {
            requests.incrementAndGet();
            byte[] response = ("data: {\"choices\":[{\"delta\":{\"content\":\"诊断结果\"}}]}\n\n"
                    + "data: [DONE]\n\n").getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "text/event-stream; charset=utf-8");
            exchange.sendResponseHeaders(200, response.length);
            exchange.getResponseBody().write(response);
            exchange.close();
        });
        server.start();
        try {
            HttpClient httpClient = mock(HttpClient.class);
            HttpClient delegate = HttpClient.newHttpClient();
            AtomicInteger attempts = new AtomicInteger();
            doAnswer(invocation -> {
                if (attempts.getAndIncrement() == 0) {
                    throw new HttpConnectTimeoutException("connect timed out");
                }
                HttpRequest request = invocation.getArgument(0);
                HttpResponse.BodyHandler<InputStream> bodyHandler = invocation.getArgument(1);
                return delegate.send(request, bodyHandler);
            }).when(httpClient).send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class));

            String baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
            OpenAiCompatibleDiagnosisChatStreamService service =
                    new OpenAiCompatibleDiagnosisChatStreamService(
                            "deepseek", "", "", "", "test-deepseek-key",
                            "deepseek-flash", baseUrl, usageLogRepository, httpClient);
            StringBuilder output = new StringBuilder();

            service.streamChat("system", "question", output::append, () -> false);

            assertEquals(2, attempts.get());
            assertEquals(1, requests.get());
            assertEquals("诊断结果", output.toString());
        } finally {
            server.stop(0);
        }
    }
}
