package org.ctc.sitegen.util;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/** Reads a generated page without what differs between runs: asset version queries and driver IDs in addresses. */
public final class BaselineHtml {

    private BaselineHtml() {
    }

    public static String unversioned(Path page) throws IOException {
        return Files.readString(page).replaceAll("\\?v=[0-9a-f]{10}\"", "\"")
                .replaceAll("driver/[0-9a-f-]{36}\\.html", "driver/00000000-0000-0000-0000-000000000000.html");
    }

    public static String withoutVersion(String reference) {
        return reference.replaceFirst("\\?v=[0-9a-f]{10}$", "");
    }
}
