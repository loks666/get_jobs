package com.getjobs.application.service;

import com.getjobs.application.mapper.AiMapper;
import com.sun.net.httpserver.HttpServer;
import org.json.JSONObject;
import org.junit.jupiter.api.Test;

import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class AiServiceTest {

    @Test
    void resolvesEndpointsForOpencodeGoAndStandardProviders() {
        AiService service = new AiService(mock(ConfigService.class), mock(AiMapper.class));

        assertEquals(
                "https://opencode.ai/zen/go/v1/chat/completions",
                service.resolveEndpoint("https://opencode.ai/zen/go/v1", "glm-5")
        );
        assertEquals(
                "https://opencode.ai/zen/go/v1/chat/completions",
                service.resolveEndpoint("https://opencode.ai/zen/go", "kimi-k2.5")
        );
        assertEquals(
                "https://opencode.ai/zen/go/v1/messages",
                service.resolveEndpoint("https://opencode.ai/zen/go/v1", "minimax-m2.5")
        );
        assertEquals(
                "https://opencode.ai/zen/go/v1/messages",
                service.resolveEndpoint("https://opencode.ai/zen/go/v1", "claude-sonnet-4-5")
        );
        assertEquals(
                "https://opencode.ai/zen/go/v1/messages",
                service.resolveEndpoint("https://opencode.ai/zen/go/v1", "opencode-go/minimax-m2.5")
        );
        assertEquals(
                "https://opencode.ai/zen/go/v1/chat/completions",
                service.resolveEndpoint("https://opencode.ai/zen/go/v1", "deepseek-v4.1-flash")
        );
        assertEquals(
                "https://api.openai.com/v1/chat/completions",
                service.resolveEndpoint("https://api.openai.com/v1/chat/completions", "gpt-5")
        );
        assertEquals(
                "https://api.openai.com/v1/responses",
                service.resolveEndpoint("https://api.openai.com/v1", "o3-mini")
        );
    }

    @Test
    void sendsOpencodeGoHeadersAndKeepsStableSessionIdAcrossRequests() throws Exception {
        List<String> sessionHeaders = new ArrayList<>();
        List<String> requestHeaders = new ArrayList<>();
        AtomicReference<String> clientHeader = new AtomicReference<>();
        AtomicReference<String> userAgentHeader = new AtomicReference<>();

        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/zen/go/v1/chat/completions", exchange -> {
            sessionHeaders.add(exchange.getRequestHeaders().getFirst("x-opencode-session"));
            requestHeaders.add(exchange.getRequestHeaders().getFirst("x-opencode-request"));
            clientHeader.set(exchange.getRequestHeaders().getFirst("x-opencode-client"));
            userAgentHeader.set(exchange.getRequestHeaders().getFirst("User-Agent"));

            byte[] responseBytes = """
                    {"id":"req-1","model":"glm-5","choices":[{"message":{"role":"assistant","content":"OK"}}]}
                    """.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, responseBytes.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(responseBytes);
            }
        });
        server.start();

        try {
            ConfigService configService = mock(ConfigService.class);
            AiService service = new AiService(configService, mock(AiMapper.class));
            String baseUrl = "http://127.0.0.1:" + server.getAddress().getPort() + "/zen/go/v1";

            Map<String, Object> first = service.testConnection(baseUrl, "sk-test", "glm-5", "ping");
            Map<String, Object> second = service.testConnection(baseUrl, "sk-test", "glm-5", "ping");

            assertEquals("OK", first.get("reply"));
            assertEquals("glm-5", first.get("model"));
            assertEquals(baseUrl + "/chat/completions", first.get("endpoint"));
            assertNotNull(first.get("latencyMs"));
            assertEquals("OK", second.get("reply"));

            assertEquals(2, sessionHeaders.size());
            assertNotNull(sessionHeaders.get(0));
            assertFalse(sessionHeaders.get(0).isBlank());
            assertEquals(sessionHeaders.get(0), sessionHeaders.get(1), "x-opencode-session should stay stable");

            assertEquals(2, requestHeaders.size());
            assertNotNull(requestHeaders.get(0));
            assertNotEquals(requestHeaders.get(0), requestHeaders.get(1), "x-opencode-request should be unique");

            assertEquals("get-jobs", clientHeader.get());
            assertTrue(userAgentHeader.get() != null && userAgentHeader.get().startsWith("get-jobs/"));
        } finally {
            server.stop(0);
        }
    }

    @Test
    void supportsAnthropicMessagesFormatOnOpencodeGo() throws Exception {
        AtomicReference<String> xApiKey = new AtomicReference<>();
        AtomicReference<String> anthropicVersion = new AtomicReference<>();
        AtomicReference<String> sessionHeader = new AtomicReference<>();
        AtomicReference<String> capturedBody = new AtomicReference<>();

        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/zen/go/v1/messages", exchange -> {
            xApiKey.set(exchange.getRequestHeaders().getFirst("x-api-key"));
            anthropicVersion.set(exchange.getRequestHeaders().getFirst("anthropic-version"));
            sessionHeader.set(exchange.getRequestHeaders().getFirst("x-opencode-session"));
            capturedBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));

            byte[] responseBytes = """
                    {
                      "id": "msg_123",
                      "model": "minimax-m2.5",
                      "content": [
                        {"type": "thinking", "thinking": "internal"},
                        {"type": "text", "text": "OK from MiniMax"}
                      ],
                      "usage": {"input_tokens": 5, "output_tokens": 4}
                    }
                    """.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, responseBytes.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(responseBytes);
            }
        });
        server.start();

        try {
            AiService service = new AiService(mock(ConfigService.class), mock(AiMapper.class));
            String baseUrl = "http://127.0.0.1:" + server.getAddress().getPort() + "/zen/go/v1";

            String reply = service.sendRequest("hello", baseUrl, "sk-go-key", "minimax-m2.5");

            assertEquals("OK from MiniMax", reply);
            assertEquals("sk-go-key", xApiKey.get());
            assertEquals("2023-06-01", anthropicVersion.get());
            assertNotNull(sessionHeader.get());
            JSONObject bodyJson = new JSONObject(capturedBody.get());
            assertEquals("minimax-m2.5", bodyJson.getString("model"));
            assertTrue(bodyJson.getInt("max_tokens") > 0);
        } finally {
            server.stop(0);
        }
    }

    @Test
    void testConnectionFallsBackToSavedConfigAndValidatesMissingFields() {
        ConfigService configService = mock(ConfigService.class);
        when(configService.getConfigValue("BASE_URL")).thenReturn("");
        when(configService.getConfigValue("API_KEY")).thenReturn("sk-test");
        when(configService.getConfigValue("MODEL")).thenReturn("glm-5");

        AiService service = new AiService(configService, mock(AiMapper.class));

        IllegalArgumentException ex = assertThrows(
                IllegalArgumentException.class,
                () -> service.testConnection(null, null, null, null)
        );
        assertTrue(ex.getMessage().contains("BASE_URL"));

        IllegalArgumentException badUrlEx = assertThrows(
                IllegalArgumentException.class,
                () -> service.testConnection("opencode.ai/zen/go/v1", "sk-test", "glm-5", null)
        );
        assertTrue(badUrlEx.getMessage().contains("http://"));
    }
}
