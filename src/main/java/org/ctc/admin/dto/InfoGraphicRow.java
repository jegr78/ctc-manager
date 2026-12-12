package org.ctc.admin.dto;

import java.util.UUID;

public record InfoGraphicRow(UUID id, String title, String slug, int bulletCount, boolean showInStream,
                             boolean posted, boolean first, boolean last) {
}
