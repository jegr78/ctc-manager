package org.ctc.live.model;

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
 * A token that opens the public live page of one pairing. Stored as is, because the admin page shows the link again.
 *
 * <p>Lives outside {@code org.ctc.domain.model}, so backup archives leave it out.
 */
@Entity
@Table(name = "live_share_tokens")
@Getter
@NoArgsConstructor
@ToString(exclude = "token")
public class LiveShareToken {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(nullable = false, length = 64)
    private String reference;

    @Column(nullable = false, unique = true, length = 64)
    private String token;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "revoked_at")
    private Instant revokedAt;

    public LiveShareToken(String reference, String token, Instant createdAt) {
        this.reference = reference;
        this.token = token;
        this.createdAt = createdAt;
    }

    public boolean isRevoked() {
        return revokedAt != null;
    }

    public void revoke(Instant at) {
        if (revokedAt == null) revokedAt = at;
    }
}
