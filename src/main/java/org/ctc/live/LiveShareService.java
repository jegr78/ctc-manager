package org.ctc.live;

import java.security.SecureRandom;
import java.time.Clock;
import java.util.Base64;
import java.util.Optional;
import java.util.regex.Pattern;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.ctc.live.model.LiveShareToken;
import org.ctc.live.repository.LiveShareTokenRepository;
import org.ctc.racecast.RacecastReference;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Issues and revokes the token that opens a pairing's public live page; one active token per pairing. */
@Slf4j
@Service
@RequiredArgsConstructor
public class LiveShareService {

    public static final String TOKEN_PATTERN = "[A-Za-z0-9_-]{43}";
    private static final Pattern TOKEN = Pattern.compile(TOKEN_PATTERN);
    private static final SecureRandom RANDOM = new SecureRandom();

    private final LiveShareTokenRepository tokens;
    private final Clock clock;

    /** Replaces the pairing's active token with a new one. */
    @Transactional
    public String issue(RacecastReference reference) {
        revokeActive(reference);
        var bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        var token = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        tokens.save(new LiveShareToken(reference.value(), token, clock.instant()));
        log.info("Issued public live link for {}", reference.value());
        return token;
    }

    @Transactional
    public void revoke(RacecastReference reference) {
        if (revokeActive(reference) > 0) log.info("Revoked public live link for {}", reference.value());
    }

    /** The relative URL of the pairing's active link. */
    @Transactional(readOnly = true)
    public Optional<String> link(RacecastReference reference) {
        return tokens.findByReferenceAndRevokedAtIsNullOrderByCreatedAtDesc(reference.value()).stream().findFirst()
                .map(active -> "/live/" + active.getToken());
    }

    @Transactional(readOnly = true)
    public Optional<RacecastReference> resolve(String token) {
        if (token == null || !TOKEN.matcher(token).matches()) return Optional.empty();
        return tokens.findByToken(token).filter(found -> !found.isRevoked())
                .flatMap(found -> RacecastReference.parse(found.getReference()));
    }

    private int revokeActive(RacecastReference reference) {
        var active = tokens.findByReferenceAndRevokedAtIsNullOrderByCreatedAtDesc(reference.value());
        var now = clock.instant();
        active.forEach(token -> token.revoke(now));
        tokens.saveAll(active);
        return active.size();
    }
}
