package com.loganalysis.agent.model;

import java.time.Instant;
import java.util.List;

/** The final report: the LLM analysis plus the facts of the incident it was produced for. */
public record AnalysisReport(
        String id,
        Instant generatedAt,
        String errorSummary,
        String likelyRootCause,
        String affectedService,
        String severity,
        String confidence,
        List<String> relevantLogLines,
        List<String> troubleshootingSteps,
        String reportingService,
        String fingerprint,
        String exceptionType,
        long occurrences,
        Instant firstSeen,
        Instant lastSeen,
        String model) {

    public static AnalysisReport of(Incident incident, LlmAnalysis a, String model) {
        return new AnalysisReport(
                incident.id(), Instant.now(),
                a.errorSummary(), a.likelyRootCause(), a.affectedService(),
                a.severity() == null ? null : a.severity().name(),
                a.confidence() == null ? null : a.confidence().name(),
                a.relevantLogLines(), a.troubleshootingSteps(),
                incident.service(), incident.fingerprint(), incident.exceptionType(),
                incident.occurrences(), incident.firstSeen(), incident.lastSeen(), model);
    }
}
