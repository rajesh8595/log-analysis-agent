package com.loganalysis.agent.monitor;

import static org.assertj.core.api.Assertions.assertThat;

import com.loganalysis.agent.model.LogEvent;
import java.time.Instant;
import org.junit.jupiter.api.Test;

class FingerprinterTest {

    private static LogEvent event(String service, String message, String stackTrace) {
        return new LogEvent("1", "logs-app", Instant.now(), "ERROR", service, message, stackTrace);
    }

    @Test
    void sameErrorWithDifferentIdsAndNumbersSharesAFingerprint() {
        var a = Fingerprinter.of(event("orders",
                "Order 48213 failed for user 'alice' after 3012 ms (request 7f3a9c1e-2b4d-4e6f-8a1b-0c2d3e4f5a6b)", null));
        var b = Fingerprinter.of(event("orders",
                "Order 99 failed for user 'bob' after 15 ms (request 11111111-2222-3333-4444-555555555555)", null));

        assertThat(a.hash()).isEqualTo(b.hash());
        assertThat(a.pattern()).isEqualTo("Order <n> failed for user <str> after <n> ms (request <uuid>)");
    }

    @Test
    void differentServicesOrMessagesGetDifferentFingerprints() {
        var orders = Fingerprinter.of(event("orders", "Connection refused to 10.0.0.12:5432", null));
        var billing = Fingerprinter.of(event("billing", "Connection refused to 10.0.0.12:5432", null));
        var other = Fingerprinter.of(event("orders", "Payment declined", null));

        assertThat(orders.hash()).isNotEqualTo(billing.hash()).isNotEqualTo(other.hash());
        assertThat(orders.pattern()).isEqualTo("Connection refused to <ip>");
    }

    @Test
    void exceptionTypeIsTakenFromTheStackTraceFirst() {
        var fp = Fingerprinter.of(event("orders", "Could not save order",
                "org.postgresql.util.PSQLException: connection timed out\n\tat org.postgresql.Driver.connect"));

        assertThat(fp.exceptionType()).isEqualTo("org.postgresql.util.PSQLException");
    }

    @Test
    void onlyTheFirstLineOfAMessageIsUsed() {
        assertThat(Fingerprinter.normalize("Unhandled error\n  at line 12\n  at line 40")).isEqualTo("Unhandled error");
    }
}
