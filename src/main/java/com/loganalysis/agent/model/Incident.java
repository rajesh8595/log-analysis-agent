package com.loganalysis.agent.model;

import java.time.Instant;
import java.util.List;

/**
 * A group of error logs from one service that share the same fingerprint.
 * This is the message published to the incident topic.
 */
public record Incident(
        String id,
        String service,
        String fingerprint,
        String exceptionType,
        String pattern,
        long occurrences,
        Instant firstSeen,
        Instant lastSeen,
        List<LogEvent> samples) {}
