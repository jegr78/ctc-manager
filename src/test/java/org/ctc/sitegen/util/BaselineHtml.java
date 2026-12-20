package org.ctc.sitegen.util;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/** Reads a generated page without the asset version queries, which change with every asset edit. */
public final class BaselineHtml {

    private BaselineHtml() {
    }

    public static String unversioned(Path page) throws IOException {
        return Files.readString(page).replaceAll("\\?v=[0-9a-f]{10}\"", "\"");
    }

    public static String withoutVersion(String reference) {
        return reference.replaceFirst("\\?v=[0-9a-f]{10}$", "");
    }
}
