package com.loganalysis.agent.api;

import com.loganalysis.agent.analysis.IncidentProcessor;
import com.loganalysis.agent.model.AnalysisReport;
import com.loganalysis.agent.model.Incident;
import com.loganalysis.agent.model.LogEvent;
import com.loganalysis.agent.monitor.Fingerprinter;
import com.loganalysis.agent.search.LogSearchClient;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/v1")
class ReportController {

    private final LogSearchClient search;
    private final IncidentProcessor processor;

    ReportController(LogSearchClient search, IncidentProcessor processor) {
        this.search = search;
        this.processor = processor;
    }

    /** Latest reports, newest first. {@code service} matches the affected or the reporting service. */
    @GetMapping("/reports")
    List<AnalysisReport> reports(@RequestParam(required = false) String service,
            @RequestParam(defaultValue = "20") int size) {
        return search.findReports(service, Math.clamp(size, 1, 200));
    }

    @GetMapping("/reports/{id}")
    AnalysisReport report(@PathVariable String id) {
        return search.findReport(id).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
    }

    /** @param logLines raw log lines to analyse; the first one is treated as the main error */
    record AnalyzeRequest(String service, List<String> logLines) {}

    /** Analyses pasted log lines on demand. The result is returned but not stored. */
    @PostMapping("/analyze")
    AnalysisReport analyze(@RequestBody AnalyzeRequest request) {
        if (request.logLines() == null || request.logLines().isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "logLines must not be empty");
        }
        String service = request.service() == null || request.service().isBlank() ? "unknown" : request.service();
        Instant now = Instant.now();
        List<LogEvent> events = request.logLines().stream()
                .map(line -> new LogEvent(null, null, null, null, service, line, null))
                .toList();
        Fingerprinter.Fingerprint fp = Fingerprinter.of(events.getFirst());
        Incident incident = new Incident(UUID.randomUUID().toString(), service, fp.hash(), fp.exceptionType(),
                fp.pattern(), 1, now, now, events);
        return processor.analyze(incident, List.of());
    }
}
