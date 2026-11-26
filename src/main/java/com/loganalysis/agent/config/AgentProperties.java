package com.loganalysis.agent.config;

import java.time.Duration;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/** All tunables of the agent, bound from the {@code agent.*} properties. */
@ConfigurationProperties("agent")
public record AgentProperties(
        @DefaultValue Search search,
        @DefaultValue Monitor monitor,
        @DefaultValue Llm llm,
        @DefaultValue Kafka kafka) {

    /**
     * Elasticsearch / OpenSearch connection and the shape of the log documents.
     *
     * @param apiKey Elasticsearch API key, sent as {@code Authorization: ApiKey ...}; wins over basic auth
     */
    public record Search(
            @DefaultValue("http://localhost:9200") String baseUrl,
            String username,
            String password,
            String apiKey,
            @DefaultValue("logs-*") String indexPattern,
            @DefaultValue("@timestamp") String timestampField,
            @DefaultValue("level") String levelField,
            @DefaultValue("service") String serviceField,
            @DefaultValue("message") String messageField,
            @DefaultValue("stack_trace") String stackTraceField,
            @DefaultValue({"ERROR", "FATAL", "CRITICAL"}) List<String> errorLevels,
            @DefaultValue("log-analysis-reports") String reportIndex,
            @DefaultValue("log-agent-state") String stateIndex) {}

    /**
     * Polling loop that turns raw error logs into incidents.
     *
     * @param initialLookback how far back to look on the first run, when no checkpoint exists yet
     * @param ingestLag stay this far behind "now" so late-arriving log documents are not missed
     * @param minOccurrences an error pattern must occur at least this often in one poll window to raise an incident
     * @param cooldown the same error pattern is not re-analysed within this period
     * @param contextWindow surrounding logs of the service are fetched this far before/after the incident
     */
    public record Monitor(
            @DefaultValue("true") boolean enabled,
            @DefaultValue("30s") Duration pollInterval,
            @DefaultValue("15m") Duration initialLookback,
            @DefaultValue("5s") Duration ingestLag,
            @DefaultValue("1000") int maxEventsPerPoll,
            @DefaultValue("1") int minOccurrences,
            @DefaultValue("15m") Duration cooldown,
            @DefaultValue("8") int maxSamplesPerIncident,
            @DefaultValue("2m") Duration contextWindow,
            @DefaultValue("40") int contextLines) {}

    /**
     * @param provider "claude" enables the built-in analyzer; any other value expects a custom LogAnalyzer bean
     * @param apiKey optional; when empty the SDK resolves credentials from the environment (ANTHROPIC_API_KEY, ...)
     * @param effort low | medium | high | xhigh | max
     * @param refusalFallback let the API reroute a request declined by a safety classifier to a fallback model
     * @param maxLogChars longest message / stack trace sent to the model; longer ones are cut and marked as such
     */
    public record Llm(
            @DefaultValue("claude") String provider,
            String apiKey,
            @DefaultValue("claude-opus-5-5") String model,
            @DefaultValue("16000") long maxTokens,
            @DefaultValue("medium") String effort,
            @DefaultValue("true") boolean refusalFallback,
            @DefaultValue("6000") int maxLogChars) {}

    public record Kafka(
            @DefaultValue("log-agent.incidents") String incidentTopic,
            @DefaultValue("log-agent.reports") String reportTopic,
            @DefaultValue("3") int partitions,
            @DefaultValue("1") short replicationFactor) {}
}
