package org.ctc.racecast.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.ToString;

/**
 * A key racecast presents as {@code Authorization: Bearer <key>}. Only its SHA-256 is stored.
 *
 * <p>Lives outside {@code org.ctc.domain.model}, so backup archives leave it out and a restore keeps it.
 */
@Entity
@Table(name = "racecast_keys")
@Getter
@NoArgsConstructor
@ToString(exclude = "keyHash")
public class RacecastKey {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(nullable = false, length = 60)
    private String label;

    @Column(name = "key_hash", nullable = false, length = 64, columnDefinition = "CHAR(64)")
    private String keyHash;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "revoked_at")
    private Instant revokedAt;

    public RacecastKey(String label, String keyHash, Instant createdAt) {
        this.label = label;
        this.keyHash = keyHash;
        this.createdAt = createdAt;
    }

    public boolean isRevoked() {
        return revokedAt != null;
    }

    public void revoke(Instant at) {
        if (revokedAt == null) revokedAt = at;
    }
}
