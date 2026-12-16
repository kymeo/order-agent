package com.orderagent.common.security;

import java.util.regex.Pattern;

/**
 * Masks Chinese mobile numbers, resident ID numbers, bank card numbers, emails, and API keys.
 */
public final class PiiSanitizer {

    private static final Pattern CN_MOBILE = Pattern.compile("(?<!\\d)(1[3-9]\\d)(\\d{4})(\\d{4})(?!\\d)");
    private static final Pattern CN_ID_CARD = Pattern.compile("(?<!\\d)(\\d{4})\\d{10}(\\d{3}[0-9Xx])(?!\\d)");
    private static final Pattern BANK_CARD = Pattern.compile("(?<!\\d)(\\d{4})\\d{8,12}(\\d{4})(?!\\d)");
    private static final Pattern EMAIL = Pattern.compile("([a-zA-Z0-9._%+-])[a-zA-Z0-9._%+-]*(@[a-zA-Z0-9.-]+\\.[a-zA-Z]{2,})");
    private static final Pattern SECRET_KEY = Pattern.compile("(?i)(sk-[a-z0-9_-]{8,}|bearer\\s+[a-z0-9._-]{8,})");

    private PiiSanitizer() {
    }

    public static String mask(String input) {
        if (input == null || input.isEmpty()) {
            return input;
        }
        String result = SECRET_KEY.matcher(input).replaceAll("[REDACTED_SECRET]");
        result = CN_ID_CARD.matcher(result).replaceAll("$1**********$2");
        result = BANK_CARD.matcher(result).replaceAll("$1********$2");
        result = CN_MOBILE.matcher(result).replaceAll("$1****$3");
        result = EMAIL.matcher(result).replaceAll("$1***$2");
        return result;
    }
}
