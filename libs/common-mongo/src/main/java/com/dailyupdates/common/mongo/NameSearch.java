package com.dailyupdates.common.mongo;

import java.util.Locale;
import java.util.regex.Pattern;

/** Finds names by how they start. Only this form of regex can use an index. */
public final class NameSearch {

    private NameSearch() {
    }

    public static String normalise(String name) {
        return name.strip().toLowerCase(Locale.ROOT);
    }

    public static Pattern startsWith(String text) {
        return Pattern.compile("^" + Pattern.quote(normalise(text)));
    }
}
