package org.ctc.domain.service;

import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.ctc.domain.model.Season;
import org.ctc.domain.model.Team;
import org.ctc.domain.model.Track;
import org.ctc.domain.repository.RaceRepository;
import org.springframework.stereotype.Service;

/** Checks planned home teams and tracks against the season's pool, its other races and pending picks. */
@Service
@RequiredArgsConstructor
public class RaceTrackSelectionService {
    private final RaceRepository races;
    private final PickReservationService reservations;

    /**
     * One race after the planned change; a race without a track or home team uses none. A race with results is
     * {@code raced}: its track counts even if it left the pool since.
     */
    public record Assignment(UUID raceId, Team home, Track track, boolean raced) {
        public Assignment(UUID raceId, Team home, Track track) { this(raceId, home, track, false); }

        public static Assignment cleared(UUID raceId) { return new Assignment(raceId, null, null); }
    }

    /**
     * The reason the assignments cannot be saved together, or null. They replace the stored selection of their races.
     * The caller holds the season lock.
     */
    public String rejection(Season season, List<Assignment> planned) {
        var changed = planned.stream().map(Assignment::raceId).filter(Objects::nonNull).collect(Collectors.toSet());
        var remaining = races.findBySeasonForSelectionUpdate(season.getId()).stream()
                .filter(r -> !changed.contains(r.getId())).filter(r -> !r.isBye())
                .filter(r -> r.getPlayoffMatchup() == null || !r.getPlayoffMatchup().isBye()).toList();
        var selections = new HashSet<List<UUID>>();
        for (var plan : planned) {
            if (plan.track() == null || plan.home() == null) continue;
            if (!plan.raced() && season.getTracks().stream().noneMatch(t -> t.getId().equals(plan.track().getId()))) {
                return "Track is not in this season's pool";
            }
            if (!season.limitsHomeSelections()) continue;
            boolean taken = remaining.stream().anyMatch(r -> r.getHomeTeam() != null && r.getTrack() != null
                    && plan.home().getId().equals(r.getHomeTeam().getId()) && plan.track().getId().equals(r.getTrack().getId()));
            boolean reserved = reservations.pending(season.getId(), true).stream()
                    .anyMatch(pending -> !pending.raceId().equals(plan.raceId())
                            && pending.teamId().equals(plan.home().getId()) && pending.trackId().equals(plan.track().getId()));
            if (reserved) return plan.track().getName() + " is reserved by another pending pick of " + plan.home().getShortName();
            if (taken || !selections.add(List.of(plan.home().getId(), plan.track().getId()))) {
                return plan.home().getShortName() + " has already used " + plan.track().getName() + " this season";
            }
        }
        return null;
    }
}
