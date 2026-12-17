package com.dts.progress.service;

import com.dts.progress.dto.request.RecordChapterAnswerRequest;
import com.dts.progress.dto.response.LearningBankCatalogResponse;
import com.dts.progress.exception.BusinessException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.client.RestClient;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class ChapterAnswerVerificationTest {
    private static final String AUTH = "Bearer test-token";
    private static final UUID USER = UUID.randomUUID();
    private static final String VERDICT = """
            {"success":true,"data":{"licenseClass":"B1","bankVersion":"bank-1",
            "chapterId":3,"questionId":701,"selectedAnswer":"A","correctAnswer":"B",
            "correct":false,"critical":true,"explanation":"From Practice"}}
            """;
    private final ObjectMapper mapper = new ObjectMapper();
    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private HttpServer server;
    private LearnerStudyProgressService service;
    private volatile int status = 200;
    private volatile String reply = VERDICT;
    private volatile String path;
    private volatile String token;
    private volatile JsonNode sent;

    @BeforeEach
    void setup() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            path = exchange.getRequestMethod() + " " + exchange.getRequestURI();
            token = exchange.getRequestHeaders().getFirst("Authorization");
            sent = mapper.readTree(exchange.getRequestBody());
            byte[] bytes = reply.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(status, bytes.length);
            try (var out = exchange.getResponseBody()) {
                out.write(bytes);
            }
        });
        server.start();
        var client = new PracticeLearningBankClient(RestClient.builder(),
                "http://127.0.0.1:" + server.getAddress().getPort());
        var catalog = mock(PracticeLearningBankClient.class);
        when(catalog.get("B1", AUTH)).thenReturn(new LearningBankCatalogResponse(
                "B1", "bank-1", 2, 1, List.of(new LearningBankCatalogResponse.Chapter(3, "III", 2, 1))));
        service = new LearnerStudyProgressService(jdbc, new TheoryCatalogResolver(catalog), client);
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    @Test
    void clientVerdictIsIgnoredAndOnlyPracticeSuppliesTheValuesWritten() throws Exception {
        var body = mapper.readValue("""
                {"licenseClass":"B1","questionId":701,"selectedAnswer":"A",
                 "isCorrect":true,"isCritical":false,"correctAnswer":"A","explanation":"Wrong"}
                """, RecordChapterAnswerRequest.class);
        var answer = service.recordChapterAnswer(USER, body.licenseClass(), 3, body.questionId(),
                body.selectedAnswer(), AUTH);
        assertEquals("POST /api/v1/questions/chapter/3/check-answer?bankVersion=bank-1", path);
        assertEquals(AUTH, token);
        assertEquals(mapper.readTree("""
                {"licenseClass":"B1","questionId":701,"selectedAnswer":"A"}
                """), sent);
        assertFalse(answer.isCorrect());
        assertEquals("B", answer.correctAnswer());
        assertEquals("From Practice", answer.explanation());
        ArgumentCaptor<Object[]> args = ArgumentCaptor.forClass(Object[].class);
        verify(jdbc).update(contains("INSERT INTO user_question_progress"), args.capture());
        assertArrayEquals(new Object[]{USER, "B1", "bank-1", 701, 3, true, "A", false, true},
                java.util.Arrays.copyOf(args.getValue(), 9));
        verifyNoMoreInteractions(jdbc);
    }

    @Test
    void correctAnswerCanBeRecordedWithoutClientFeedback() {
        reply = VERDICT.replace("\"correctAnswer\":\"B\"", "\"correctAnswer\":\"A\"")
                .replace("\"correct\":false", "\"correct\":true").replace("\"critical\":true", "\"critical\":false");
        assertTrue(service.recordChapterAnswer(USER, "b1", 3, 701, " a ", AUTH).isCorrect());
    }

    @ParameterizedTest
    @ValueSource(ints = {400, 401, 403, 404, 409, 500, 503})
    void failureDoesNotWrite(int code) {
        status = code;
        var ex = assertThrows(BusinessException.class,
                () -> service.recordChapterAnswer(USER, "B1", 3, 701, "A", AUTH));
        assertEquals(switch (code) {
            case 400, 409 -> code;
            case 401, 403 -> 403;
            default -> 503;
        }, ex.getStatus().value());
        verifyNoInteractions(jdbc);
    }

    @ParameterizedTest
    @ValueSource(strings = {"bank-1", "701", "B1", "\"chapterId\":3", "\"selectedAnswer\":\"A\"",
            "\"critical\":true", "\"correct\":false", "\"success\":true", "\"correctAnswer\":\"B\""})
    void mismatchedOrIncompleteVerdictDoesNotWrite(String part) {
        reply = VERDICT.replace(part, switch (part) {
            case "bank-1", "B1" -> "different";
            case "701" -> "702";
            case "\"chapterId\":3" -> "\"chapterId\":4";
            case "\"selectedAnswer\":\"A\"" -> "\"selectedAnswer\":\"B\"";
            case "\"correctAnswer\":\"B\"" -> "\"correctAnswer\":\"A\"";
            case "\"critical\":true" -> "\"critical\":null";
            case "\"success\":true" -> "\"success\":false";
            default -> "\"correct\":null";
        });
        assertThrows(BusinessException.class, () -> service.recordChapterAnswer(USER, "B1", 3, 701, "A", AUTH));
        verifyNoInteractions(jdbc);
    }

    @Test
    void disconnectedPracticeDoesNotWrite() {
        server.stop(0);
        assertThrows(BusinessException.class, () -> service.recordChapterAnswer(USER, "B1", 3, 701, "A", AUTH));
        verifyNoInteractions(jdbc);
    }
}
