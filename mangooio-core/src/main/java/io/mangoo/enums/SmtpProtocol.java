package io.mangoo.enums;

import io.mangoo.constants.Default;

import java.util.Locale;

public enum SmtpProtocol {
    SMTPS,
    STARTTLS,
    CLEAR;

    private static final String UNKNOWN = "smtp.protocol must be smtps, smtptls or smtp";
    private static final String CLEARTEXT_IN_PROD = "smtp.protocol smtp sends mail in cleartext and is only allowed in dev and test";

    public static SmtpProtocol parse(String protocol) {
        String normalized = protocol == null ? "" : protocol.trim().toLowerCase(Locale.ENGLISH);
        return switch (normalized) {
            case Default.SMTP_PROTOCOL -> SMTPS;
            case Default.SMTP_PROTOCOL_STARTTLS -> STARTTLS;
            case Default.SMTP_PROTOCOL_CLEAR -> CLEAR;
            default -> null;
        };
    }

    public static SmtpProtocol require(String protocol) {
        SmtpProtocol parsed = parse(protocol);
        if (parsed == null) {
            throw new IllegalArgumentException(UNKNOWN);
        }
        return parsed;
    }

    /** Null when the protocol is allowed in this mode. Cleartext exists for the test server, so production refuses it. */
    public static String failure(String protocol, Mode mode) {
        SmtpProtocol parsed = parse(protocol);
        if (parsed == null) {
            return UNKNOWN;
        }
        if (parsed == CLEAR && mode == Mode.PROD) {
            return CLEARTEXT_IN_PROD;
        }
        return null;
    }
}
