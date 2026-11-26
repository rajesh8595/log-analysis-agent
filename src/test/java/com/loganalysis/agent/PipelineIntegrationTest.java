package com.loganalysis.agent;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.loganalysis.agent.analysis.LogAnalyzer;
import com.loganalysis.agent.model.LlmAnalysis;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.test.context.EmbeddedKafka;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Runs the whole pipeline against an embedded Kafka broker and a minimal fake of the
 * Elasticsearch/OpenSearch REST API, with the LLM replaced by a stub:
 * poll -> group -> incident topic -> analysis -> report index + report topic.
 */
@SpringBootTest(properties = {
        "spring.kafka.bootstrap-servers=${spring.embedded.kafka.brokers}",
        "agent.llm.provider=stub",
        "agent.monitor.poll-interval=500ms",
        "agent.monitor.ingest-lag=0s"
})
@EmbeddedKafka(partitions = 1)
class PipelineIntegrationTest {

    static final FakeSearchEngine engine = new FakeSearchEngine();

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("agent.search.base-url", engine::url);
    }

    @AfterAll
    static void stop() {
        engine.stop();
    }

    @TestConfiguration
    static class Stubs {
        final AtomicInteger analyses = new AtomicInteger();
        final List<String> publishedReports = new CopyOnWriteArrayList<>();

        @Bean
        LogAnalyzer stubAnalyzer() {
            return (incident, context) -> {
                analyses.incrementAndGet();
                return new LogAnalyzer.Result(new LlmAnalysis(
                        incident.occurrences() + " failures: " + incident.pattern(),
                        "Database connection pool exhausted (" + context.size() + " context lines)",
                        "orders-db", LlmAnalysis.Severity.HIGH, LlmAnalysis.Confidence.MEDIUM,
                        List.of(incident.samples().getFirst().message()),
                        List.of("Check active connections", "Raise the pool size")), "stub-model");
            };
        }

        @KafkaListener(topics = "log-agent.reports", groupId = "test-report-reader")
        void onReport(String report) {
            publishedReports.add(report);
        }
    }

    @Autowired Stubs stubs;
    @Autowired ObjectMapper json;

    @Test
    void errorLogsBecomeOneStoredAndPublishedReport() throws Exception {
        await().atMost(Duration.ofSeconds(60)).until(() -> !stubs.publishedReports.isEmpty());

        // The three error logs differ only in the order number, so they form a single incident.
        JsonNode report = json.readTree(stubs.publishedReports.getFirst());
        assertThat(report.path("reportingService").asString()).isEqualTo("orders");
        assertThat(report.path("affectedService").asString()).isEqualTo("orders-db");
        assertThat(report.path("occurrences").asLong()).isEqualTo(3);
        assertThat(report.path("errorSummary").asString()).isEqualTo("3 failures: Could not save order <n>");
        assertThat(report.path("likelyRootCause").asString()).contains("3 context lines");
        assertThat(report.path("exceptionType").asString()).isEqualTo("java.sql.SQLTransientConnectionException");
        assertThat(report.path("troubleshootingSteps")).hasSize(2);

        // The same report is stored in the report index under the incident id.
        String stored = engine.documents.get("/log-analysis-reports/_doc/" + report.path("id").asString());
        assertThat(stored).isNotNull();
        assertThat(json.readTree(stored).path("severity").asString()).isEqualTo("HIGH");

        // The checkpoint is persisted, and later polls that see the same pattern stay quiet (cooldown).
        assertThat(engine.documents).containsKey("/log-agent-state/_doc/checkpoint");
        int searchesSoFar = engine.errorSearches.get();
        await().atMost(Duration.ofSeconds(20)).until(() -> engine.errorSearches.get() >= searchesSoFar + 2);
        assertThat(stubs.analyses.get()).isEqualTo(1);
        assertThat(stubs.publishedReports).hasSize(1);
    }

    /** Answers the handful of REST calls the agent makes; ignores the query and always returns the same logs. */
    static class FakeSearchEngine {
        final Map<String, String> documents = new ConcurrentHashMap<>();
        final AtomicInteger errorSearches = new AtomicInteger();
        private final HttpServer server;

        FakeSearchEngine() {
            try {
                server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            } catch (IOException e) {
                throw new IllegalStateException(e);
            }
            server.createContext("/", this::handle);
            server.start();
        }

        String url() {
            return "http://127.0.0.1:" + server.getAddress().getPort();
        }

        void stop() {
            server.stop(0);
        }

        private void handle(HttpExchange ex) throws IOException {
            String path = ex.getRequestURI().getPath();
            String body = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            switch (ex.getRequestMethod()) {
                case "PUT" -> {
                    documents.put(path, body);
                    respond(ex, 201, "{\"result\":\"created\"}");
                }
                case "GET" -> {
                    String doc = documents.get(path);
                    if (doc == null) {
                        respond(ex, 404, "{\"found\":false}");
                    } else {
                        respond(ex, 200, "{\"found\":true,\"_source\":" + doc + "}");
                    }
                }
                case "POST" -> {
                    if (body.contains("match_phrase")) {
                        respond(ex, 200, hits(hit("c1", "INFO", "Starting checkout"),
                                hit("c2", "WARN", "HikariPool-1 - Connection is not available"),
                                hit("c3", "ERROR", "Could not save order 1001")));
                    } else {
                        errorSearches.incrementAndGet();
                        respond(ex, 200, hits(hit("e1", "ERROR", "Could not save order 1001"),
                                hit("e2", "ERROR", "Could not save order 1002"),
                                hit("e3", "ERROR", "Could not save order 1003")));
                    }
                }
                default -> respond(ex, 405, "{}");
            }
        }

        private static String hit(String id, String level, String message) {
            return """
                    {"_id":"%s","_index":"logs-app","_source":{"@timestamp":"%s","level":"%s","service":"orders",\
                    "message":"%s","stack_trace":"java.sql.SQLTransientConnectionException: timeout after 30000ms"}}"""
                    .formatted(id, Instant.now(), level, message);
        }

        private static String hits(String... hits) {
            return "{\"hits\":{\"total\":{\"value\":" + hits.length + "},\"hits\":[" + String.join(",", hits) + "]}}";
        }

        private static void respond(HttpExchange ex, int status, String body) throws IOException {
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().add("Content-Type", "application/json");
            ex.sendResponseHeaders(status, bytes.length);
            try (var out = ex.getResponseBody()) {
                out.write(bytes);
            }
        }
    }
}
