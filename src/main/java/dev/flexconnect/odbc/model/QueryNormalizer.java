package dev.flexconnect.odbc.model;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Collapses whitespace and lowercases so fixture queries match by shape. */
public final class QueryNormalizer {
    private QueryNormalizer() {
    }

    public static String normalize(String query) {
        String[] parts = query.trim().split("\\s+");
        List<String> words = new ArrayList<>();
        for (String part : parts) {
            if (!part.isEmpty()) {
                words.add(part);
            }
        }
        return String.join(" ", words).toLowerCase(Locale.ROOT);
    }
}
