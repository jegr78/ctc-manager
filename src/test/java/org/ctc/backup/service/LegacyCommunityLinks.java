package org.ctc.backup.service;

import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.Map;

/** Takes the community links out of a current export, because schemas before 42 have none. */
public final class LegacyCommunityLinks {

    public static final String FILE = "data/community-links.json";

    private LegacyCommunityLinks() {
    }

    public static void remove(Map<String, byte[]> files, ObjectNode manifest) {
        files.remove(FILE);
        removeCount(manifest);
    }

    public static void removeCount(ObjectNode manifest) {
        if (manifest.get("table_counts") instanceof ObjectNode counts) counts.remove("community_links");
    }
}
