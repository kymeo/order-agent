package com.orderagent.agent.rag;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;

/**
 * Chinese text tokenisation for PG 'simple' tsvector: CJK runs become character bigrams, ASCII runs become lowercase words.
 */
public final class PolicyTextTokenizer {

    private PolicyTextTokenizer() {
    }

    public static List<String> tokens(String text) {
        List<String> out = new ArrayList<>();
        if (text == null || text.isBlank()) {
            return out;
        }
        StringBuilder run = new StringBuilder();
        boolean runCjk = false;
        for (int i = 0; i < text.length(); ) {
            int cp = text.codePointAt(i);
            i += Character.charCount(cp);
            if (isHan(cp)) {
                if (!runCjk && run.length() > 0) {
                    out.add(run.toString());
                    run.setLength(0);
                }
                runCjk = true;
                run.appendCodePoint(cp);
            } else if (Character.isLetterOrDigit(cp)) {
                if (runCjk && run.length() > 0) {
                    flushCjk(run, out);
                    run.setLength(0);
                }
                runCjk = false;
                run.appendCodePoint(Character.toLowerCase(cp));
            } else if (run.length() > 0) {
                if (runCjk) {
                    flushCjk(run, out);
                } else {
                    out.add(run.toString());
                }
                run.setLength(0);
            }
        }
        if (run.length() > 0) {
            if (runCjk) {
                flushCjk(run, out);
            } else {
                out.add(run.toString());
            }
        }
        return out;
    }

    public static String bigramText(String text) {
        return String.join(" ", tokens(text));
    }

    public static String toTsQuery(String text) {
        LinkedHashSet<String> unique = new LinkedHashSet<>(tokens(text));
        if (unique.isEmpty()) {
            return null;
        }
        StringBuilder query = new StringBuilder();
        for (String token : unique) {
            if (query.length() > 0) {
                query.append(" | ");
            }
            query.append(token.replace("'", ""));
        }
        return query.toString();
    }

    private static boolean isHan(int cp) {
        return Character.UnicodeScript.of(cp) == Character.UnicodeScript.HAN;
    }

    private static void flushCjk(StringBuilder run, List<String> out) {
        int[] cps = run.codePoints().toArray();
        if (cps.length == 1) {
            out.add(new String(Character.toChars(cps[0])));
            return;
        }
        for (int i = 0; i + 1 < cps.length; i++) {
            out.add(new String(Character.toChars(cps[i])) + new String(Character.toChars(cps[i + 1])));
        }
    }
}
