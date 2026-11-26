package com.loganalysis.agent.search;

import com.loganalysis.agent.config.AgentProperties;
import com.loganalysis.agent.model.AnalysisReport;
import com.loganalysis.agent.model.LogEvent;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Talks to Elasticsearch or OpenSearch through the plain REST API. Only endpoints and query
 * clauses that behave the same on both engines are used, so no engine-specific client is needed.
 */
@Component
public class LogSearchClient {

    private static final String SEARCH_PARAMS = "?ignore_unavailable=true&allow_no_indices=true";
    private static final int MAX_PAGE = 500;

    private final RestClient http;
    private final ObjectMapper json;
    private final AgentProperties.Search cfg;

    public LogSearchClient(RestClient.Builder builder, ObjectMapper json, AgentProperties props) {
        this.cfg = props.search();
        this.json = json;
        RestClient.Builder b = builder.baseUrl(cfg.baseUrl())
                .defaultHeader(HttpHeaders.ACCEPT, MediaType.APPLICATION_JSON_VALUE);
        if (StringUtils.hasText(cfg.apiKey())) {
            b.defaultHeader(HttpHeaders.AUTHORIZATION, "ApiKey " + cfg.apiKey());
        } else if (StringUtils.hasText(cfg.username())) {
            String token = Base64.getEncoder().encodeToString(
                    (cfg.username() + ":" + Optional.ofNullable(cfg.password()).orElse("")).getBytes());
            b.defaultHeader(HttpHeaders.AUTHORIZATION, "Basic " + token);
        }
        this.http = b.build();
    }

    /** Result of one poll: the events that were read and how many matched in total. */
    public record ErrorPage(List<LogEvent> events, long totalMatches) {}

    /** Error-level logs with {@code from < timestamp <= to}, oldest first, at most {@code limit}. */
    public ErrorPage findErrorLogs(Instant from, Instant to, int limit) {
        List<Map<String, Object>> levels = cfg.errorLevels().stream()
                .map(l -> Map.<String, Object>of("term",
                        Map.of(cfg.levelField(), Map.of("value", l, "case_insensitive", true))))
                .toList();
        Map<String, Object> query = Map.of("bool", Map.of("filter", List.of(
                timeRange("gt", from, to),
                Map.of("bool", Map.of("should", levels, "minimum_should_match", 1)))));

        List<LogEvent> events = new ArrayList<>();
        long total = 0;
        while (events.size() < limit) {
            int size = Math.min(MAX_PAGE, limit - events.size());
            JsonNode res = search(cfg.indexPattern(), query, "asc", events.size(), size);
            total = res.path("hits").path("total").path("value").asLong(0);
            List<LogEvent> page = toEvents(res);
            events.addAll(page);
            if (page.size() < size) {
                break;
            }
        }
        return new ErrorPage(events, Math.max(total, events.size()));
    }

    /** The latest logs of any level for one service inside the given time range, oldest first. */
    public List<LogEvent> findServiceLogs(String service, Instant from, Instant to, int limit) {
        Map<String, Object> query = Map.of("bool", Map.of("filter", List.of(
                timeRange("gte", from, to),
                Map.of("match_phrase", Map.of(cfg.serviceField(), service)))));
        List<LogEvent> events = new ArrayList<>(toEvents(search(cfg.indexPattern(), query, "desc", 0, limit)));
        Collections.reverse(events);
        return events;
    }

    public void saveReport(AnalysisReport report) {
        put(cfg.reportIndex(), report.id(), json.writeValueAsString(report));
    }

    public Optional<AnalysisReport> findReport(String id) {
        return get(cfg.reportIndex(), id).map(src -> json.treeToValue(src, AnalysisReport.class));
    }

    /** Most recent reports first, optionally restricted to one affected or reporting service. */
    public List<AnalysisReport> findReports(String service, int limit) {
        Map<String, Object> query = StringUtils.hasText(service)
                ? Map.of("multi_match", Map.of("query", service, "type", "phrase",
                        "fields", List.of("affectedService", "reportingService")))
                : Map.of("match_all", Map.of());
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("size", limit);
        body.put("query", query);
        body.put("sort", List.of(Map.of("generatedAt", Map.of("order", "desc", "unmapped_type", "date"))));
        JsonNode res = post("/" + cfg.reportIndex() + "/_search" + SEARCH_PARAMS, body);
        List<AnalysisReport> reports = new ArrayList<>();
        for (JsonNode hit : res.path("hits").path("hits")) {
            reports.add(json.treeToValue(hit.path("_source"), AnalysisReport.class));
        }
        return reports;
    }

    public Optional<Instant> loadCheckpoint() {
        return get(cfg.stateIndex(), "checkpoint")
                .map(src -> src.path("lastTimestamp").asString(null))
                .map(Instant::parse);
    }

    public void saveCheckpoint(Instant checkpoint) {
        put(cfg.stateIndex(), "checkpoint", json.writeValueAsString(Map.of(
                "lastTimestamp", checkpoint.toString(), "updatedAt", Instant.now().toString())));
    }

    // ---------------------------------------------------------------- helpers

    private Map<String, Object> timeRange(String lowerOp, Instant from, Instant to) {
        return Map.of("range", Map.of(cfg.timestampField(), Map.of(
                lowerOp, from.truncatedTo(ChronoUnit.MILLIS).toString(),
                "lte", to.truncatedTo(ChronoUnit.MILLIS).toString(),
                "format", "strict_date_optional_time")));
    }

    private JsonNode search(String index, Map<String, Object> query, String order, int from, int size) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("from", from);
        body.put("size", size);
        body.put("track_total_hits", true);
        body.put("query", query);
        body.put("sort", List.of(Map.of(cfg.timestampField(), Map.of("order", order, "unmapped_type", "date"))));
        return post("/" + index + "/_search" + SEARCH_PARAMS, body);
    }

    private JsonNode post(String path, Map<String, Object> body) {
        String res = http.post().uri(path)
                .contentType(MediaType.APPLICATION_JSON)
                .body(json.writeValueAsString(body))
                .retrieve().body(String.class);
        return json.readTree(res);
    }

    private void put(String index, String id, String body) {
        http.put().uri("/{index}/_doc/{id}", index, id)
                .contentType(MediaType.APPLICATION_JSON)
                .body(body)
                .retrieve().toBodilessEntity();
    }

    private Optional<JsonNode> get(String index, String id) {
        try {
            String res = http.get().uri("/{index}/_doc/{id}", index, id).retrieve().body(String.class);
            JsonNode node = json.readTree(res);
            return node.path("found").asBoolean(false) ? Optional.of(node.path("_source")) : Optional.empty();
        } catch (HttpClientErrorException.NotFound e) {
            return Optional.empty();
        }
    }

    private List<LogEvent> toEvents(JsonNode response) {
        List<LogEvent> events = new ArrayList<>();
        for (JsonNode hit : response.path("hits").path("hits")) {
            JsonNode src = hit.path("_source");
            events.add(new LogEvent(
                    hit.path("_id").asString(""),
                    hit.path("_index").asString(""),
                    parseTimestamp(field(src, cfg.timestampField())),
                    text(field(src, cfg.levelField()), "UNKNOWN"),
                    text(field(src, cfg.serviceField()), "unknown"),
                    text(field(src, cfg.messageField()), ""),
                    text(field(src, cfg.stackTraceField()), null)));
        }
        return events;
    }

    /** Resolves {@code a.b.c} both as a literal key and as a path through nested objects. */
    private static JsonNode field(JsonNode source, String name) {
        JsonNode direct = source.path(name);
        if (!direct.isMissingNode() || !name.contains(".")) {
            return direct;
        }
        JsonNode node = source;
        for (String part : name.split("\\.")) {
            node = node.path(part);
        }
        return node;
    }

    private static String text(JsonNode node, String fallback) {
        if (node.isMissingNode() || node.isNull()) {
            return fallback;
        }
        return node.isValueNode() ? node.asString() : node.toString();
    }

    private static Instant parseTimestamp(JsonNode node) {
        if (node.isNumber()) {
            return Instant.ofEpochMilli(node.asLong());
        }
        String value = node.asString("");
        try {
            return Instant.parse(value);
        } catch (DateTimeParseException e) {
            try {
                return OffsetDateTime.parse(value).toInstant();
            } catch (DateTimeParseException e2) {
                return Instant.now();
            }
        }
    }
}
