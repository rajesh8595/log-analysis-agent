package com.loganalysis.agent.monitor;

import com.loganalysis.agent.config.AgentProperties;
import com.loganalysis.agent.model.Incident;
import com.loganalysis.agent.model.LogEvent;
import com.loganalysis.agent.search.LogSearchClient;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

/**
 * Continuously polls the log store for new error logs, groups them into incidents and
 * publishes each incident to Kafka. The analysis itself happens downstream, so a slow or
 * unavailable LLM never blocks log monitoring.
 */
@Component
public class LogMonitor {

    private static final Logger log = LoggerFactory.getLogger(LogMonitor.class);

    private final LogSearchClient search;
    private final KafkaTemplate<String, String> kafka;
    private final ObjectMapper json;
    private final TaskScheduler scheduler;
    private final AgentProperties.Monitor cfg;
    private final String incidentTopic;

    /** fingerprint -> time the last incident was raised for it */
    private final Map<String, Instant> recentlyRaised = new ConcurrentHashMap<>();
    private Instant checkpoint;

    public LogMonitor(LogSearchClient search, KafkaTemplate<String, String> kafka, ObjectMapper json,
            TaskScheduler scheduler, AgentProperties props) {
        this.search = search;
        this.kafka = kafka;
        this.json = json;
        this.scheduler = scheduler;
        this.cfg = props.monitor();
        this.incidentTopic = props.kafka().incidentTopic();
    }

    @EventListener(ApplicationReadyEvent.class)
    void start() {
        if (!cfg.enabled()) {
            log.info("Log monitoring is disabled (agent.monitor.enabled=false)");
            return;
        }
        scheduler.scheduleWithFixedDelay(this::pollSafely, cfg.pollInterval());
        log.info("Log monitoring started, polling every {}", cfg.pollInterval());
    }

    private void pollSafely() {
        try {
            poll();
        } catch (Exception e) {
            // The checkpoint is not advanced, so the same window is retried on the next tick.
            log.warn("Poll failed, will retry: {}", e.toString());
        }
    }

    /** Runs one poll cycle. Returns the number of incidents published. */
    synchronized int poll() throws Exception {
        Instant now = Instant.now();
        if (checkpoint == null) {
            checkpoint = search.loadCheckpoint().orElse(now.minus(cfg.initialLookback()));
        }
        Instant from = checkpoint;
        Instant to = now.minus(cfg.ingestLag()).truncatedTo(ChronoUnit.MILLIS);
        if (!to.isAfter(from)) {
            return 0;
        }

        LogSearchClient.ErrorPage page = search.findErrorLogs(from, to, cfg.maxEventsPerPoll());
        if (page.totalMatches() > page.events().size()) {
            log.warn("{} error logs between {} and {}; only the first {} were read. Occurrence counts are a lower bound.",
                    page.totalMatches(), from, to, page.events().size());
        }

        List<Incident> incidents = group(page.events()).stream()
                .filter(i -> i.occurrences() >= cfg.minOccurrences())
                .filter(i -> !inCooldown(i.fingerprint(), now))
                .toList();

        List<CompletableFuture<?>> sends = new ArrayList<>();
        for (Incident incident : incidents) {
            sends.add(kafka.send(incidentTopic, incident.service(), json.writeValueAsString(incident)));
        }
        CompletableFuture.allOf(sends.toArray(CompletableFuture[]::new)).get(30, TimeUnit.SECONDS);

        incidents.forEach(i -> recentlyRaised.put(i.fingerprint(), now));
        recentlyRaised.values().removeIf(raised -> raised.plus(cfg.cooldown()).isBefore(now));
        checkpoint = to;
        search.saveCheckpoint(to);

        if (!page.events().isEmpty()) {
            log.info("Read {} error logs ({} .. {}), raised {} incident(s)", page.events().size(), from, to, incidents.size());
        }
        return incidents.size();
    }

    private boolean inCooldown(String fingerprint, Instant now) {
        Instant raised = recentlyRaised.get(fingerprint);
        return raised != null && raised.plus(cfg.cooldown()).isAfter(now);
    }

    List<Incident> group(List<LogEvent> events) {
        record Group(Fingerprinter.Fingerprint fingerprint, List<LogEvent> events) {}
        Map<String, Group> groups = new LinkedHashMap<>();
        for (LogEvent event : events) {
            Fingerprinter.Fingerprint fp = Fingerprinter.of(event);
            groups.computeIfAbsent(fp.hash(), k -> new Group(fp, new ArrayList<>())).events().add(event);
        }
        return groups.values().stream().map(g -> {
            List<LogEvent> all = g.events();
            return new Incident(
                    UUID.randomUUID().toString(),
                    all.getFirst().service(),
                    g.fingerprint().hash(),
                    g.fingerprint().exceptionType(),
                    g.fingerprint().pattern(),
                    all.size(),
                    all.getFirst().timestamp(),
                    all.getLast().timestamp(),
                    sample(all, cfg.maxSamplesPerIncident()));
        }).toList();
    }

    /** Keeps the first and the most recent occurrences, which usually tell the most. */
    private static List<LogEvent> sample(List<LogEvent> events, int max) {
        if (events.size() <= max) {
            return List.copyOf(events);
        }
        int head = max / 2;
        List<LogEvent> picked = new ArrayList<>(events.subList(0, head));
        picked.addAll(events.subList(events.size() - (max - head), events.size()));
        return picked;
    }
}
