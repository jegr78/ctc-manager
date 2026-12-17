package org.ctc.admin.service;

import java.util.ArrayList;
import java.util.List;

/** Splits a ranked list into portrait pages of at most {@link #MAX_ROWS} rows, as even as possible. */
public final class SocialPages {

    public static final int MAX_ROWS = 10;

    private SocialPages() {
    }

    public static <T> List<List<T>> split(List<T> rows) {
        if (rows.size() <= MAX_ROWS) return List.of(rows);
        int pages = (rows.size() + MAX_ROWS - 1) / MAX_ROWS;
        int size = (rows.size() + pages - 1) / pages;
        var out = new ArrayList<List<T>>(pages);
        for (int from = 0; from < rows.size(); from += size) {
            out.add(List.copyOf(rows.subList(from, Math.min(rows.size(), from + size))));
        }
        return out;
    }
}
