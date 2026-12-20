package com.oviagent.host.util;

import java.security.SecureRandom;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;

/** 与 Python {@code ovi_agent.util} 对齐的时间戳与 ID 工具。 */
public final class Util {

    private static final SecureRandom RANDOM = new SecureRandom();
    private static final DateTimeFormatter ISO_MILLIS =
            DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'").withZone(ZoneOffset.UTC);

    private Util() {}

    /** UTC ISO-8601 时间戳，形如 {@code 2026-12-20T09:00:00.123Z}。 */
    public static String now() {
        return ISO_MILLIS.format(Instant.now());
    }

    /** 32 位小写十六进制 UUID（去掉连字符）。 */
    public static String uid() {
        byte[] bytes = new byte[16];
        RANDOM.nextBytes(bytes);
        StringBuilder sb = new StringBuilder(32);
        for (byte b : bytes) {
            sb.append(Character.forDigit((b >> 4) & 0xF, 16)).append(Character.forDigit(b & 0xF, 16));
        }
        return sb.toString();
    }
}
