package org.ctc.admin.service;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.ctc.admin.dto.RaceResultForm;
import org.ctc.domain.model.RaceLineup;
import org.ctc.domain.model.RaceOutcome;
import org.ctc.domain.repository.RaceLineupRepository;
import org.ctc.domain.repository.RaceRepository;
import org.ctc.racecast.RacecastResultService;
import org.ctc.racecast.RacecastResultService.DraftReview;
import org.ctc.racecast.RacecastText;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Prefills a leg's results editor from an open racecast draft and lists what the admin must look at. */
@Service
@RequiredArgsConstructor
public class RacecastReviewService {

    static final int NAME_MAX = 60;

    private final RacecastResultService racecastResults;
    private final RaceRepository races;
    private final RaceLineupRepository lineups;

    /** The review and editor rows of draft {@code draftId}, empty unless it is the open draft of race {@code raceId}. */
    public record Prefill(DraftReview review, List<RaceResultForm> rows, List<String> notes) {

        public Prefill {
            rows = List.copyOf(rows);
            notes = List.copyOf(notes);
        }
    }

    @Transactional(readOnly = true)
    public Optional<Prefill> prefill(UUID raceId, UUID draftId, List<RaceResultForm> editorRows) {
        var review = racecastResults.review(raceId).filter(open -> open.draftId().equals(draftId));
        if (review.isEmpty()) return Optional.empty();
        var race = races.findById(raceId);
        if (race.isEmpty()) return Optional.empty();
        var lineup = lineups.findByRaceId(raceId).stream()
                .collect(Collectors.toMap(entry -> entry.getDriver().getId(), Function.identity(), (first, second) -> first));
        return Optional.of(apply(review.get(), editorRows, !race.get().getResults().isEmpty(), lineup));
    }

    private static Prefill apply(DraftReview review, List<RaceResultForm> editorRows, boolean storedResults,
                                 Map<UUID, RaceLineup> lineup) {
        var rows = new ArrayList<>(editorRows);
        var notes = new ArrayList<String>();
        var byDriver = rows.stream().filter(row -> row.getDriverId() != null)
                .collect(Collectors.toMap(RaceResultForm::getDriverId, Function.identity(), (first, second) -> first));
        var placed = new HashSet<UUID>();
        for (var line : review.lines()) {
            var name = RacecastText.limit(line.name(), NAME_MAX);
            if (line.exactDriverId() == null) {
                notes.add(line.similarPsnId() == null
                        ? "P%d %s matches no driver. Add the name as an alias and reload.".formatted(line.pos(), name)
                        : "P%d %s matches no driver. Similar: %s. Add the name as an alias and reload."
                                .formatted(line.pos(), name, line.similarPsnId()));
                continue;
            }
            var row = byDriver.get(line.exactDriverId());
            if (row == null && lineup.containsKey(line.exactDriverId())) {
                row = rowOf(lineup.get(line.exactDriverId()));
                rows.add(row);
                byDriver.put(row.getDriverId(), row);
            }
            if (row == null) {
                notes.add("P%d %s is not in this race's lineup.".formatted(line.pos(), name));
                continue;
            }
            if (row.getOutcome() == RaceOutcome.DNS) {
                row.setOutcome(RaceOutcome.FINISHED);
                row.setRacePoints(true);
                notes.add("%s was saved as DNS and is now placed P%d.".formatted(row.getDriverPsnId(), line.pos()));
            }
            row.setPosition(line.pos());
            row.setFastestLap(review.fastest() != null && review.fastest().equals(line.entry()));
            placed.add(row.getDriverId());
        }
        var grid = review.grid();
        if (grid.isEmpty()) notes.add("racecast sent no qualifying order for this race. Enter the qualifying positions.");
        for (var row : rows) {
            if (row.getDriverId() == null) continue;
            if (!grid.isEmpty()) {
                row.setQualiPosition(grid.getOrDefault(row.getDriverId(), 0));
                if (!grid.containsKey(row.getDriverId()))
                    notes.add("%s has no qualifying position from racecast. Enter it.".formatted(row.getDriverPsnId()));
            } else if (!storedResults) {
                row.setQualiPosition(0);
            }
            if (!placed.contains(row.getDriverId())) {
                row.setPosition(0);
                row.setFastestLap(false);
                notes.add("%s has no position in the classification.".formatted(row.getDriverPsnId()));
            }
        }
        return new Prefill(review, rows, notes);
    }

    private static RaceResultForm rowOf(RaceLineup entry) {
        var row = new RaceResultForm();
        row.setDriverId(entry.getDriver().getId());
        row.setDriverPsnId(entry.shownPsnId());
        row.setTeamShortName(entry.getTeam().getShortName());
        return row;
    }
}
