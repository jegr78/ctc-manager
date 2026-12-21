package org.ctc.admin.service;

import java.util.Optional;
import java.util.UUID;
import org.ctc.domain.exception.EntityNotFoundException;
import org.ctc.domain.repository.RaceRepository;
import org.ctc.live.LiveScoreService;
import org.ctc.live.LiveShareService;
import org.ctc.racecast.RacecastEventService;
import org.ctc.racecast.RacecastReference;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** The public live link block of the admin pairing and live pages. */
@Service
public class LiveLinkAdminService {

    private final LiveShareService shares;
    private final RacecastEventService events;
    private final RaceRepository races;
    private final String publicBaseUrl;

    public LiveLinkAdminService(LiveShareService shares, RacecastEventService events, RaceRepository races,
                                @Value("${ctc.live.public-base-url:}") String publicBaseUrl) {
        this.shares = shares;
        this.events = events;
        this.races = races;
        this.publicBaseUrl = publicBaseUrl;
    }

    /**
     * {@code path} and {@code url} are null while no link is active; {@code url} starts with
     * {@code ctc.live.public-base-url} when set, else with the admin request's origin. {@code raceId} names the live
     * page the actions return to, or null for the pairing page.
     */
    public record LiveLink(String reference, String path, String url, UUID raceId) { }

    @Transactional(readOnly = true)
    public LiveLink forReference(String reference, String baseUrl) {
        return view(parse(reference), baseUrl, null);
    }

    /** Whether the race is a leg of a pairing that has a live page: no bye, walkover or unready matchup. */
    @Transactional(readOnly = true)
    public boolean available(UUID raceId) {
        return races.findById(raceId).flatMap(LiveScoreService::referenceOf)
                .flatMap(reference -> events.pairing(reference.value()))
                .filter(pairing -> pairing.legs().stream().anyMatch(leg -> leg.getId().equals(raceId)))
                .isPresent();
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
        var origin = publicBaseUrl == null || publicBaseUrl.isBlank() ? baseUrl : publicBaseUrl.strip();
        while (origin.endsWith("/")) origin = origin.substring(0, origin.length() - 1);
        return new LiveLink(reference.value(), path, path == null ? null : origin + path, raceId);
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
