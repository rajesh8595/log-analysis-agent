package com.loganalysis.agent.model;

import java.time.Instant;

/** One log document read from Elasticsearch / OpenSearch. */
public record LogEvent(
        String id,
        String index,
        Instant timestamp,
        String level,
        String service,
        String message,
        String stackTrace) {}
