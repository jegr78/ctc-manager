package org.ctc.domain.service;

import java.util.UUID;

/** Published inside the transaction that stores a team signup. */
public record TeamSignupReceived(UUID signupId) {
}
