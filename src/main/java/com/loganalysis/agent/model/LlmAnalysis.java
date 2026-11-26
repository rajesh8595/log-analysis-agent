package com.loganalysis.agent.model;

import com.fasterxml.jackson.annotation.JsonPropertyDescription;
import java.util.List;

/** The structured answer requested from the LLM. The JSON schema is derived from this record. */
public record LlmAnalysis(
        @JsonPropertyDescription("Two or three sentences: what is failing, how often, and the visible impact.")
        String errorSummary,
        @JsonPropertyDescription("The most probable underlying cause, with the evidence from the logs that supports it. "
                + "Say so plainly when the logs are not enough to be sure.")
        String likelyRootCause,
        @JsonPropertyDescription("Name of the service where the fault most likely originates. "
                + "May differ from the reporting service when the logs point to a failing dependency.")
        String affectedService,
        Severity severity,
        @JsonPropertyDescription("How well the logs support the stated root cause.")
        Confidence confidence,
        @JsonPropertyDescription("Up to 10 log lines copied verbatim from the input that best show the problem.")
        List<String> relevantLogLines,
        @JsonPropertyDescription("Ordered, concrete troubleshooting steps: what to check first, how, and what to do about it.")
        List<String> troubleshootingSteps) {

    public enum Severity { CRITICAL, HIGH, MEDIUM, LOW }

    public enum Confidence { HIGH, MEDIUM, LOW }
}
