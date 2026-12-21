package org.ctc.live;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;
import org.ctc.racecast.RacecastReference;
import org.ctc.testsupport.CtcDevSpringBootContext;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.annotation.Transactional;

@CtcDevSpringBootContext
@Tag("integration")
@Transactional
class LiveShareServiceIT {

    @Autowired LiveShareService shares;

    @Test
    void givenIssuedToken_whenIssuingAgain_thenOldTokenResolvesNothing() {
        // given
        var reference = RacecastReference.match(UUID.randomUUID());
        var old = shares.issue(reference);

        // when
        var fresh = shares.issue(reference);

        // then
        assertThat(shares.resolve(old)).as("issuing again revokes the previous token").isEmpty();
        assertThat(shares.resolve(fresh)).contains(reference);
        assertThat(shares.link(reference)).contains("/live/" + fresh);
    }

    @Test
    void whenIssuing_thenTokenIs32RandomBytesInBase64UrlWithoutPadding() {
        // when
        var token = shares.issue(RacecastReference.playoff(UUID.randomUUID()));

        // then
        assertThat(token).as("43 base64url characters encode 32 bytes").matches("[A-Za-z0-9_-]{43}");
    }

    @Test
    void givenIssuedToken_whenRevoking_thenNoLinkAndTokenResolvesNothing() {
        // given
        var reference = RacecastReference.match(UUID.randomUUID());
        var token = shares.issue(reference);

        // when
        shares.revoke(reference);

        // then
        assertThat(shares.resolve(token)).isEmpty();
        assertThat(shares.link(reference)).isEmpty();
    }

    @Test
    void givenTokensOfTwoPairings_whenIssuingForOne_thenTheOtherStaysValid() {
        // given
        var first = RacecastReference.match(UUID.randomUUID());
        var second = RacecastReference.match(UUID.randomUUID());
        var kept = shares.issue(second);

        // when
        shares.issue(first);

        // then
        assertThat(shares.resolve(kept)).contains(second);
    }

    @Test
    void givenUnknownOrMalformedToken_whenResolving_thenEmpty() {
        // when / then
        assertThat(shares.resolve("A".repeat(43))).isEmpty();
        assertThat(shares.resolve(null)).isEmpty();
        assertThat(shares.resolve("x".repeat(500))).isEmpty();
    }
}
