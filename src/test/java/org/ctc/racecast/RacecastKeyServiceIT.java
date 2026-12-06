package org.ctc.racecast;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.ctc.domain.exception.ValidationException;
import org.ctc.racecast.repository.RacecastKeyRepository;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

@SpringBootTest
@ActiveProfiles("dev")
@Tag("integration")
@Transactional
class RacecastKeyServiceIT {

    @Autowired RacecastKeyService keys;
    @Autowired RacecastKeyRepository repository;

    @Test
    void givenIssuedKey_whenAuthenticating_thenAcceptedAndOnlyItsHashIsStored() {
        // given
        var issued = keys.issue("Test-Profile CTC");

        // when
        var accepted = keys.isAccepted(issued.key());

        // then
        assertThat(issued.key()).as("a key carries 256 random bits as hex").matches("[0-9a-f]{64}");
        assertThat(accepted).as("the issued key authenticates").isTrue();
        var stored = repository.findById(issued.id()).orElseThrow();
        assertThat(stored.getKeyHash()).as("only the SHA-256 of the key is stored")
                .isEqualTo(RacecastKeyService.hash(issued.key())).isNotEqualTo(issued.key());
        assertThat(stored.getLabel()).isEqualTo("Test-Profile CTC");
    }

    @Test
    void givenRevokedKey_whenAuthenticating_thenRejected() {
        // given
        var issued = keys.issue("Test-Profile Revoked");
        var other = keys.issue("Test-Profile Kept");

        // when
        keys.revoke(issued.id());

        // then
        assertThat(keys.isAccepted(issued.key())).as("a revoked key no longer authenticates").isFalse();
        assertThat(keys.isAccepted(other.key())).as("revoking one key leaves the others valid").isTrue();
        assertThat(repository.findById(issued.id()).orElseThrow().getRevokedAt()).isNotNull();
    }

    @Test
    void givenUnknownOrBlankKey_whenAuthenticating_thenRejected() {
        // when / then
        assertThat(keys.isAccepted("0".repeat(64))).as("an unknown key is rejected").isFalse();
        assertThat(keys.isAccepted("")).as("a blank key is rejected").isFalse();
        assertThat(keys.isAccepted(null)).as("a missing key is rejected").isFalse();
    }

    @Test
    void givenBlankOrOverlongLabel_whenIssuing_thenRejectWithoutStoringAKey() {
        // given
        long before = repository.count();

        // when / then
        assertThatThrownBy(() -> keys.issue("  ")).isInstanceOf(ValidationException.class)
                .hasMessageContaining("label");
        assertThatThrownBy(() -> keys.issue("x".repeat(61))).isInstanceOf(ValidationException.class)
                .hasMessageContaining("60");
        assertThat(repository.count()).as("a rejected label stores no key").isEqualTo(before);
    }
}
