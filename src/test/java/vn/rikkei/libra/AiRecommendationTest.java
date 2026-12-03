package vn.rikkei.libra;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.not;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest
@AutoConfigureMockMvc
class AiRecommendationTest {

    private static HttpServer fakeLlmServer;
    private static final ObjectMapper OM = new ObjectMapper();
    private static final AtomicInteger CALL_COUNT = new AtomicInteger(0);
    private static final List<String> CAPTURED_BODIES = new CopyOnWriteArrayList<>();
    private static final List<String> CAPTURED_AUTH_HEADERS = new CopyOnWriteArrayList<>();
    private static final Queue<FakeReply> REPLY_QUEUE = new ConcurrentLinkedQueue<>();
    private static volatile FakeReply defaultReply = new FakeReply(200, "{\"recommendations\":[]}", 0);

    record FakeReply(int statusCode, String content, long delayMillis) {
    }

    @DynamicPropertySource
    static void registerLlmProps(DynamicPropertyRegistry registry) throws Exception {
        fakeLlmServer = HttpServer.create(new InetSocketAddress(0), 0);
        fakeLlmServer.createContext("/chat/completions", exchange -> {
            CALL_COUNT.incrementAndGet();
            String auth = exchange.getRequestHeaders().getFirst("Authorization");
            if (auth != null) {
                CAPTURED_AUTH_HEADERS.add(auth);
            }
            byte[] reqBytes = exchange.getRequestBody().readAllBytes();
            CAPTURED_BODIES.add(new String(reqBytes, StandardCharsets.UTF_8));

            FakeReply next = REPLY_QUEUE.poll();
            FakeReply reply = next != null ? next : defaultReply;
            if (reply.delayMillis() > 0) {
                try {
                    Thread.sleep(reply.delayMillis());
                } catch (InterruptedException ignored) {
                    Thread.currentThread().interrupt();
                }
            }

            byte[] respBytes;
            if (reply.statusCode() >= 200 && reply.statusCode() < 300) {
                String json = OM.writeValueAsString(Map.of(
                        "choices", List.of(Map.of("message", Map.of("role", "assistant", "content", reply.content())))));
                respBytes = json.getBytes(StandardCharsets.UTF_8);
            } else {
                respBytes = reply.content().getBytes(StandardCharsets.UTF_8);
            }
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(reply.statusCode(), respBytes.length);
            exchange.getResponseBody().write(respBytes);
            exchange.close();
        });
        fakeLlmServer.start();

        registry.add("llm.base-url", () -> "http://localhost:" + fakeLlmServer.getAddress().getPort());
        registry.add("llm.api-key", () -> "test-secret-key");
        registry.add("llm.model", () -> "test-gemini-model");
        registry.add("llm.timeout-seconds", () -> "1");
    }

    @AfterAll
    static void stopServer() {
        if (fakeLlmServer != null) {
            fakeLlmServer.stop(0);
        }
    }

    @Autowired
    private MockMvc mvc;

    @BeforeEach
    void resetFakeLlm() {
        CALL_COUNT.set(0);
        CAPTURED_BODIES.clear();
        CAPTURED_AUTH_HEADERS.clear();
        REPLY_QUEUE.clear();
        defaultReply = new FakeReply(200, "{\"recommendations\":[]}", 0);
    }

    @Test
    void recommend_validRequestSendsProperLlmPayloadAndMapsDbFields() throws Exception {
        defaultReply = new FakeReply(200, """
                {"recommendations": [
                  {"bookId": 2, "reason": "Truyện trinh thám kinh điển, mỗi vụ án ngắn"}
                ]}
                """, 0);

        String body = """
                { "query": "  Tôi thích truyện trinh thám  ", "limit": 2 }
                """;

        mvc.perform(post("/api/ai/recommendations")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.query").value("Tôi thích truyện trinh thám"))
                .andExpect(jsonPath("$.model").value("test-gemini-model"))
                .andExpect(jsonPath("$.items", hasSize(1)))
                .andExpect(jsonPath("$.items[0].bookId").value(2))
                .andExpect(jsonPath("$.items[0].title").value("Sherlock Holmes Toàn Tập"))
                .andExpect(jsonPath("$.items[0].author").value("Arthur Conan Doyle"))
                .andExpect(jsonPath("$.items[0].reason").value("Truyện trinh thám kinh điển, mỗi vụ án ngắn"));

        assertEquals(1, CALL_COUNT.get());
        assertEquals("Bearer test-secret-key", CAPTURED_AUTH_HEADERS.get(0));

        JsonNode sent = OM.readTree(CAPTURED_BODIES.get(0));
        assertEquals("test-gemini-model", sent.path("model").asText());
        assertEquals("system", sent.path("messages").get(0).path("role").asText());
        assertEquals("user", sent.path("messages").get(1).path("role").asText());

        String systemPrompt = sent.path("messages").get(0).path("content").asText();
        String userPrompt = sent.path("messages").get(1).path("content").asText();
        assertTrue(systemPrompt.contains("Sherlock Holmes Toàn Tập"));
        assertFalse(systemPrompt.contains("Án Mạng Trên Chuyến Tàu Tốc Hành")); // available_copies = 0 must be excluded
        assertFalse(systemPrompt.contains("Tôi thích truyện trinh thám")); // user query must NOT be in system prompt
        assertEquals("Tôi thích truyện trinh thám", userPrompt);
    }

    @Test
    void recommend_filtersInvalidOutOfStockDuplicatesAndEnforcesLimit() throws Exception {
        // Book 6 has available_copies = 0, book 99999 does not exist, book 2 is duplicated, 3 valid remain -> cut at limit 2
        defaultReply = new FakeReply(200, """
                {"recommendations": [
                  {"bookId": 99999, "reason": "Bịa id"},
                  {"bookId": 6, "reason": "Hết bản"},
                  {"bookId": 7, "reason": "Khoa học vũ trụ"},
                  {"bookId": 2, "reason": "Trinh thám"},
                  {"bookId": 2, "reason": "Trùng lặp"},
                  {"bookId": 1, "reason": "Tiểu thuyết"}
                ]}
                """, 0);

        String body = """
                { "query": "gợi ý sách hay", "limit": 2 }
                """;

        mvc.perform(post("/api/ai/recommendations")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(2)))
                .andExpect(jsonPath("$.items[0].bookId").value(7))
                .andExpect(jsonPath("$.items[1].bookId").value(2));
    }

    @Test
    void recommend_parsesMarkdownWrappedJsonAndReturnsEmptyWhenNoValidBook() throws Exception {
        defaultReply = new FakeReply(200, """
                Đây là gợi ý dành cho bạn:
                ```json
                {"recommendations": [{"bookId": 99999, "reason": "Không tồn tại"}]}
                ```
                Hy vọng bạn thích!
                """, 0);

        mvc.perform(post("/api/ai/recommendations")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"query\": \"sách bất kỳ\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(0)))
                .andExpect(jsonPath("$.model").value("test-gemini-model"));
    }

    @Test
    void recommend_retriesOnceOnBadJsonAndSucceedsOnSecondTry() throws Exception {
        REPLY_QUEUE.add(new FakeReply(200, "Xin lỗi tôi không trả JSON được", 0));
        REPLY_QUEUE.add(new FakeReply(200, "{\"recommendations\": [{\"bookId\": 1, \"reason\": \"Nhẹ nhàng\"}]}", 0));

        mvc.perform(post("/api/ai/recommendations")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"query\": \"truyện tình cảm\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(1)))
                .andExpect(jsonPath("$.items[0].bookId").value(1));

        assertEquals(2, CALL_COUNT.get());
    }

    @Test
    void recommend_returns502AiBadOutputWhenRetryAlsoInvalid() throws Exception {
        REPLY_QUEUE.add(new FakeReply(200, "không phải json", 0));
        REPLY_QUEUE.add(new FakeReply(200, "{\"wrong_key\": []}", 0));

        mvc.perform(post("/api/ai/recommendations")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"query\": \"truyện\"}"))
                .andExpect(status().isBadGateway())
                .andExpect(jsonPath("$.status").value(502))
                .andExpect(jsonPath("$.error").value("AI_BAD_OUTPUT"))
                .andExpect(jsonPath("$.message", not(containsString("test-secret-key"))));

        assertEquals(2, CALL_COUNT.get());
    }

    @Test
    void recommend_returns503AiUnavailableOnHttpErrorAndTimeout() throws Exception {
        REPLY_QUEUE.add(new FakeReply(500, "{\"error\":\"upstream down\"}", 0));

        mvc.perform(post("/api/ai/recommendations")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"query\": \"truyện\"}"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.status").value(503))
                .andExpect(jsonPath("$.error").value("AI_UNAVAILABLE"))
                .andExpect(jsonPath("$.message", not(containsString("test-secret-key"))));

        assertEquals(1, CALL_COUNT.get());

        // Timeout case (timeout-seconds=1, delay=2000ms)
        REPLY_QUEUE.add(new FakeReply(200, "{\"recommendations\":[]}", 2000));

        mvc.perform(post("/api/ai/recommendations")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"query\": \"truyện\"}"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.status").value(503))
                .andExpect(jsonPath("$.error").value("AI_UNAVAILABLE"));
    }

    @Test
    void recommend_validationFailureReturns400WithoutCallingLlm() throws Exception {
        mvc.perform(post("/api/ai/recommendations")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"query\": \"   \", \"limit\": 2}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.error").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.details[0].field").value("query"));

        mvc.perform(post("/api/ai/recommendations")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"query\": \"hợp lệ\", \"limit\": 6}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.error").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.details[0].field").value("limit"));

        String tooLong = "a".repeat(501);
        mvc.perform(post("/api/ai/recommendations")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"query\": \"" + tooLong + "\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.error").value("VALIDATION_FAILED"));

        assertEquals(0, CALL_COUNT.get());
    }
}
