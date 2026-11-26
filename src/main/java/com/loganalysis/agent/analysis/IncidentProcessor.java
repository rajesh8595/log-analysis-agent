package com.loganalysis.agent.analysis;

import com.loganalysis.agent.config.AgentProperties;
import com.loganalysis.agent.model.AnalysisReport;
import com.loganalysis.agent.model.Incident;
import com.loganalysis.agent.model.LogEvent;
import com.loganalysis.agent.search.LogSearchClient;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

/**
 * Consumes incidents, has them analysed, and delivers the report: indexed into the report
 * index (for the REST API and dashboards) and published to the report topic (for alerting,
 * ticketing or chat integrations).
 */
@Component
public class IncidentProcessor {

    private static final Logger log = LoggerFactory.getLogger(IncidentProcessor.class);

    private final LogAnalyzer analyzer;
    private final LogSearchClient search;
    private final KafkaTemplate<String, String> kafka;
    private final ObjectMapper json;
    private final AgentProperties props;

    public IncidentProcessor(LogAnalyzer analyzer, LogSearchClient search, KafkaTemplate<String, String> kafka,
            ObjectMapper json, AgentProperties props) {
        this.analyzer = analyzer;
        this.search = search;
        this.kafka = kafka;
        this.json = json;
        this.props = props;
    }

    @KafkaListener(topics = "${agent.kafka.incident-topic:log-agent.incidents}")
    void onIncident(String payload) {
        Incident incident;
        try {
            incident = json.readValue(payload, Incident.class);
        } catch (RuntimeException e) {
            throw new AnalysisException("Unreadable incident message", e);
        }
        AnalysisReport report = analyze(incident, contextFor(incident));
        // The report id is the incident id, so a redelivered incident overwrites instead of duplicating.
        search.saveReport(report);
        kafka.send(props.kafka().reportTopic(), report.affectedService(), json.writeValueAsString(report));
        log.info("Report {} [{}] {}: {}", report.id(), report.severity(), report.affectedService(), report.errorSummary());
    }

    public AnalysisReport analyze(Incident incident, List<LogEvent> context) {
        LogAnalyzer.Result result = analyzer.analyze(incident, context);
        return AnalysisReport.of(incident, result.analysis(), result.model());
    }

    private List<LogEvent> contextFor(Incident incident) {
        AgentProperties.Monitor cfg = props.monitor();
        if (cfg.contextLines() <= 0 || "unknown".equals(incident.service())) {
            return List.of();
        }
        try {
            return search.findServiceLogs(incident.service(),
                    incident.firstSeen().minus(cfg.contextWindow()),
                    incident.lastSeen().plus(cfg.contextWindow()),
                    cfg.contextLines());
        } catch (RuntimeException e) {
            // Context improves the analysis but is not required for it.
            log.warn("Could not load context logs for incident {}: {}", incident.id(), e.toString());
            return List.of();
        }
    }
}
