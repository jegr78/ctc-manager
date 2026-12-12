package org.ctc.domain.service;

import java.util.UUID;

/** Published inside the writing transaction; {@code graphicId} is null when a graphic was deleted. */
public record InfoGraphicChangedEvent(UUID seasonId, UUID graphicId) {
}
