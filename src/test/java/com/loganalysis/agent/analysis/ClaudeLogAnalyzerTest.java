package com.loganalysis.agent.analysis;

import static org.assertj.core.api.Assertions.assertThat;

import com.loganalysis.agent.config.AgentProperties;
import com.loganalysis.agent.model.Incident;
import com.loganalysis.agent.model.LogEvent;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Checks the request that would be sent to Claude, without calling the API. */
class ClaudeLogAnalyzerTest {

    private static final Instant T = Instant.parse("2026-11-26T10:00:00Z");

    @Test
    void requestCarriesIncidentSamplesContextAndASchemaForTheAnswer() {
        var cfg = new AgentProperties.Llm("claude", null, "claude-opus-5-5", 16000, "medium", true, 50);
        var analyzer = new ClaudeLogAnalyzer(null, cfg);
        var sample = new LogEvent("1", "logs-app", T, "ERROR", "orders", "Could not save order 42",
                "org.postgresql.util.PSQLException: " + "x".repeat(100));
        var incident = new Incident("inc-1", "orders", "abc", "org.postgresql.util.PSQLException",
                "Could not save order <n>", 7, T, T.plusSeconds(30), List.of(sample));
        var context = List.of(new LogEvent("2", "logs-app", T.minusSeconds(5), "WARN", "orders",
                "HikariPool-1 - Connection is not available", null));

        var request = analyzer.buildRequest(incident, context);
        String body = request.rawParams()._body().toString();

        assertThat(body)
                .contains("claude-opus-5-5")
                .contains("occurrences: 7")
                .contains("Could not save order 42")
                .contains("HikariPool-1 - Connection is not available")
                .contains("[truncated")
                .contains("troubleshootingSteps")
                .contains("likelyRootCause");
    }
}
