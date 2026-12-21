package org.ctc.admin.service;

import java.util.Optional;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.ctc.domain.exception.EntityNotFoundException;
import org.ctc.domain.repository.RaceRepository;
import org.ctc.live.LiveScoreService;
import org.ctc.live.LiveShareService;
import org.ctc.racecast.RacecastEventService;
import org.ctc.racecast.RacecastReference;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** The public live link block of the admin pairing and live pages. */
@Service
@RequiredArgsConstructor
public class LiveLinkAdminService {

    private final LiveShareService shares;
    private final RacecastEventService events;
    private final RaceRepository races;

    /**
     * {@code path} and {@code url} are null while no link is active; {@code raceId} names the live page the actions
     * return to, or null for the pairing page.
     */
    public record LiveLink(String reference, String path, String url, UUID raceId) { }

    @Transactional(readOnly = true)
    public LiveLink forReference(String reference, String baseUrl) {
        return view(parse(reference), baseUrl, null);
    }

    @Transactional(readOnly = true)
    public Optional<LiveLink> forRace(UUID raceId, String baseUrl) {
        return races.findById(raceId).flatMap(LiveScoreService::referenceOf)
                .filter(reference -> events.pairing(reference.value()).isPresent())
                .map(reference -> view(reference, baseUrl, raceId));
    }

    public void issue(String reference) {
        shares.issue(pairing(reference));
    }

    public void revoke(String reference) {
        shares.revoke(parse(reference));
    }

    /** The admin page an issue or revoke returns to. */
    public String returnPath(String reference, UUID raceId) {
        if (raceId != null) return "/admin/races/" + raceId + "/live";
        var parsed = parse(reference);
        return parsed.kind() == RacecastReference.Kind.MATCH
                ? "/admin/matches/" + parsed.id() : "/admin/playoffs/matchup/" + parsed.id();
    }

    private LiveLink view(RacecastReference reference, String baseUrl, UUID raceId) {
        var path = shares.link(reference).orElse(null);
        return new LiveLink(reference.value(), path, path == null ? null : baseUrl + path, raceId);
    }

    private RacecastReference pairing(String reference) {
        var parsed = parse(reference);
        if (events.pairing(parsed.value()).isEmpty()) throw new EntityNotFoundException("Live pairing", parsed.value());
        return parsed;
    }

    private static RacecastReference parse(String reference) {
        return RacecastReference.parse(reference)
                .orElseThrow(() -> new EntityNotFoundException("Live pairing", String.valueOf(reference)));
    }
}
