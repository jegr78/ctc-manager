package org.ctc.domain.service;

import java.util.UUID;

/** Published inside the transaction that deletes an info graphic. */
public record InfoGraphicDeletedEvent(UUID graphicId) {
}
