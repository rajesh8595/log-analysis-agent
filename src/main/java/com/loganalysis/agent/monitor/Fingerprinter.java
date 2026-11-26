package com.loganalysis.agent.monitor;

import com.loganalysis.agent.model.LogEvent;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Reduces an error log to a stable pattern so that repeats of the same problem, which differ
 * only in ids, numbers or timestamps, land in the same group.
 */
public final class Fingerprinter {

    private static final Pattern EXCEPTION = Pattern.compile(
            "\\b((?:[a-zA-Z_$][\\w$]*\\.)*[A-Z][\\w$]*(?:Exception|Error|Failure|Fault))\\b");
    private static final Pattern TIMESTAMP = Pattern.compile(
            "\\d{4}-\\d{2}-\\d{2}[T ]\\d{2}:\\d{2}:\\d{2}(?:[.,]\\d+)?(?:Z|[+-]\\d{2}:?\\d{2})?");
    private static final Pattern UUID = Pattern.compile(
            "\\b[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}\\b");
    private static final Pattern IP = Pattern.compile("\\b\\d{1,3}(?:\\.\\d{1,3}){3}(?::\\d+)?\\b");
    private static final Pattern HEX = Pattern.compile("\\b(?:0x[0-9a-fA-F]+|(?=[0-9a-fA-F]*\\d)[0-9a-fA-F]{8,})\\b");
    private static final Pattern QUOTED = Pattern.compile("'[^']*'|\"[^\"]*\"");
    private static final Pattern NUMBER = Pattern.compile("\\d+");
    private static final int MAX_PATTERN_LENGTH = 200;

    private Fingerprinter() {}

    public record Fingerprint(String hash, String exceptionType, String pattern) {}

    public static Fingerprint of(LogEvent event) {
        String exceptionType = exceptionType(event);
        String pattern = normalize(event.message());
        String key = event.service() + '|' + exceptionType + '|' + pattern;
        return new Fingerprint(sha1(key).substring(0, 16), exceptionType, pattern);
    }

    static String normalize(String message) {
        String line = message == null ? "" : message.strip().lines().findFirst().orElse("");
        line = TIMESTAMP.matcher(line).replaceAll("<ts>");
        line = UUID.matcher(line).replaceAll("<uuid>");
        line = IP.matcher(line).replaceAll("<ip>");
        line = HEX.matcher(line).replaceAll("<hex>");
        line = QUOTED.matcher(line).replaceAll("<str>");
        line = NUMBER.matcher(line).replaceAll("<n>");
        line = line.replaceAll("\\s+", " ");
        return line.length() > MAX_PATTERN_LENGTH ? line.substring(0, MAX_PATTERN_LENGTH) : line;
    }

    private static String exceptionType(LogEvent event) {
        for (String text : new String[] {event.stackTrace(), event.message()}) {
            if (text != null) {
                Matcher m = EXCEPTION.matcher(text);
                if (m.find()) {
                    return m.group(1);
                }
            }
        }
        return "";
    }

    private static String sha1(String value) {
        try {
            return HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-1").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
