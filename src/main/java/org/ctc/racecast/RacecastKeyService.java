package org.ctc.racecast;

import static org.ctc.util.LogSanitizer.sanitize;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Clock;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.ctc.domain.exception.EntityNotFoundException;
import org.ctc.domain.exception.ValidationException;
import org.ctc.racecast.model.RacecastKey;
import org.ctc.racecast.repository.RacecastKeyRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Issues, lists and revokes the keys racecast profiles use, and checks a presented key. */
@Slf4j
@Service
@RequiredArgsConstructor
public class RacecastKeyService {

    static final int LABEL_MAX = 60;
    private static final SecureRandom RANDOM = new SecureRandom();

    private final RacecastKeyRepository keys;
    private final Clock clock;

    public record IssuedKey(UUID id, String label, String key) {
        @Override
        public String toString() {
            return "IssuedKey[id=" + id + ", label=" + label + "]";
        }
    }

    @Transactional
    public IssuedKey issue(String label) {
        var trimmed = label == null ? "" : label.strip();
        if (trimmed.isEmpty()) throw new ValidationException("Enter a label for the racecast key");
        if (trimmed.codePointCount(0, trimmed.length()) > LABEL_MAX)
            throw new ValidationException("The key label may have at most " + LABEL_MAX + " characters");
        if (trimmed.codePoints().anyMatch(Character::isISOControl))
            throw new ValidationException("The key label may not contain control characters");
        var bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        var key = HexFormat.of().formatHex(bytes);
        var saved = keys.save(new RacecastKey(trimmed, hash(key), clock.instant()));
        log.info("Issued racecast key {} labelled {}", saved.getId(), sanitize(trimmed));
        return new IssuedKey(saved.getId(), trimmed, key);
    }

    @Transactional
    public void revoke(UUID id) {
        var key = keys.findById(id).orElseThrow(() -> new EntityNotFoundException("RacecastKey", id));
        key.revoke(clock.instant());
        log.info("Revoked racecast key {}", id);
    }

    @Transactional(readOnly = true)
    public List<RacecastKey> list() {
        return keys.findAllByOrderByCreatedAtDesc();
    }

    @Transactional(readOnly = true)
    public boolean isAccepted(String presented) {
        return presented != null && !presented.isEmpty() && keys.existsByKeyHashAndRevokedAtIsNull(hash(presented));
    }

    static String hash(String key) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(key.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is unavailable", e);
        }
    }
}
