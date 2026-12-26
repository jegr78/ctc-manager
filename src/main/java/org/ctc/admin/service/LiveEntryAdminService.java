package org.ctc.admin.service;

import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.IntStream;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.ctc.admin.dto.LiveEntryForm;
import org.ctc.domain.exception.EntityNotFoundException;
import org.ctc.domain.repository.RaceRepository;
import org.ctc.live.LiveEntryService;
import org.ctc.live.LiveEntryService.LiveEntryRow;
import org.ctc.live.LiveEntryService.StoredLive;
import org.ctc.live.LiveMode;
import org.ctc.live.LivePositionResolver.LiveSource;
import org.ctc.live.LiveScoreService;
import org.ctc.live.LiveScoreService.Board;
import org.ctc.live.LiveScoreService.LegView;
import org.ctc.live.LiveScoreService.Row;
import org.ctc.live.LiveTelemetryMemory.Telemetry;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Prepares the admin live entry page of a leg and saves its form. */
@Slf4j
@Service
@RequiredArgsConstructor
public class LiveEntryAdminService {

    private final RaceRepository races;
    private final LiveScoreService live;
    private final LiveEntryService entries;
    private final Clock clock;

    /** {@code raceLabel} is null for the only race. {@code legPoints} and {@code total} follow the pairing's team order, {@code firstShortName} first. */
    public record LivePage(UUID raceId, UUID seasonId, String title, String raceLabel, int legCount, String firstShortName,
                           String secondShortName, boolean saved, LiveMode mode, int revision, String telemetryLabel,
                           List<PageRow> rows, List<String> warnings, int[] legPoints, int[] total, String chatLine) {
    }

    /** {@code raceEditable} is false where fresh telemetry sets the race position in telemetry mode. */
    public record PageRow(UUID driverId, String psnId, String teamShortName, Integer position, String outcome, String sourceLabel,
                          String shift, Integer qualiPosition, boolean fastestLap, int points, boolean raceEditable) {
    }

    @Transactional(readOnly = true)
    public LivePage page(UUID raceId) {
        var race = races.findById(raceId).orElseThrow(() -> new EntityNotFoundException("Race", raceId));
        var board = LiveScoreService.referenceOf(race).flatMap(live::board)
                .orElseThrow(() -> new EntityNotFoundException("Live pairing of race", raceId));
        int index = IntStream.range(0, board.legs().size())
                .filter(i -> board.legs().get(i).raceId().equals(raceId)).findFirst()
                .orElseThrow(() -> new EntityNotFoundException("Live race", raceId));
        return page(board, index);
    }

    /** The form for the stored manual values, never the effective ones, so saving does not pin telemetry values. */
    @Transactional(readOnly = true)
    public LiveEntryForm form(LivePage page) {
        var stored = entries.stored(page.raceId());
        var manual = stored.map(StoredLive::rows).orElse(Map.of());
        var form = new LiveEntryForm();
        form.setRevision(page.revision());
        form.setMode(page.mode() == null ? LiveMode.TELEMETRY : page.mode());
        for (var row : page.rows()) {
            var entry = manual.get(row.driverId());
            form.getRows().add(new LiveEntryForm.Row(row.driverId(), entry == null ? null : entry.racePosition(),
                    entry == null ? null : entry.qualiPosition()));
            if (entry != null && entry.fastestLap()) form.setFastestLapDriverId(row.driverId());
        }
        return form;
    }

    /** Orders a submitted form's rows like the page and adds rows for drivers it lacks. */
    public void align(LivePage page, LiveEntryForm form) {
        var order = new HashMap<UUID, Integer>();
        for (int i = 0; i < page.rows().size(); i++) order.put(page.rows().get(i).driverId(), i);
        form.getRows().sort(Comparator.comparingInt(row -> order.getOrDefault(row.getDriverId(), Integer.MAX_VALUE)));
        var present = form.getRows().stream().map(LiveEntryForm.Row::getDriverId).toList();
        page.rows().stream().filter(row -> !present.contains(row.driverId()))
                .forEach(row -> form.getRows().add(new LiveEntryForm.Row(row.driverId(), null, null)));
    }

    /** In telemetry mode a race position typed for a driver whose fresh telemetry sets it is dropped. */
    public int save(UUID raceId, LiveEntryForm form) {
        var rows = form.entries();
        if (form.getMode() == LiveMode.TELEMETRY) {
            var fixed = live.leg(raceId).telemetryFixed();
            rows = rows.stream().map(row -> fixed.contains(row.driverId())
                    ? new LiveEntryRow(row.driverId(), null, row.qualiPosition(), row.fastestLap()) : row).toList();
        }
        return entries.save(raceId, form.getRevision(), form.getMode(), rows);
    }

    /**
     * Copies the current effective race and qualifying positions and fastest lap into manual mode and returns the
     * message for the admin. A position two drivers share stays with one of them, fresh telemetry before stale, and
     * the message names the other.
     */
    public String takeOver(UUID raceId) {
        var leg = live.leg(raceId);
        var stale = leg.telemetry() == null ? Set.<UUID>of() : leg.telemetry().staleDrivers();
        var racePositions = new HashSet<Integer>();
        var qualiPositions = new HashSet<Integer>();
        var withoutRace = new ArrayList<String>();
        var withoutQuali = new ArrayList<String>();
        var rows = new ArrayList<LiveEntryRow>();
        for (var row : leg.rows().stream().sorted(Comparator.comparing(row -> stale.contains(row.driverId()))).toList()) {
            var position = claim(row.position(), racePositions, row, withoutRace);
            var quali = claim(row.qualiPosition(), qualiPositions, row, withoutQuali);
            if (position == null && quali == null && !row.fastestLap()) continue;
            rows.add(new LiveEntryRow(row.driverId(), position, quali, row.fastestLap()));
        }
        entries.save(raceId, leg.revision(), LiveMode.MANUAL, rows);
        log.info("Took over current live positions of race {} into manual mode", raceId);
        return "Took over the current order in manual mode." + missing("race", withoutRace) + missing("qualifying", withoutQuali);
    }

    private static Integer claim(Integer position, Set<Integer> taken, Row row, List<String> leftOut) {
        if (position == null || taken.add(position)) return position;
        leftOut.add(row.psnId());
        return null;
    }

    private static String missing(String kind, List<String> drivers) {
        return drivers.isEmpty() ? "" : " Enter the " + kind + " position of " + String.join(", ", drivers)
                + ", another driver holds it too.";
    }

    private LivePage page(Board board, int index) {
        var leg = board.legs().get(index);
        var first = board.first().shortName();
        var second = board.second().shortName();
        var rows = leg.rows().stream().map(row -> pageRow(leg, row)).toList();
        int legCount = board.legs().size();
        var chatLine = "Provisional: %s %d : %d %s".formatted(first, leg.legPoints()[0], leg.legPoints()[1], second)
                + (board.numbered() ? " · " + board.raceLabel(index) : "") + (legCount > 1 ? " · Total %d : %d".formatted(board.total()[0], board.total()[1]) : "");
        return new LivePage(leg.raceId(), board.seasonId(), board.title(), board.raceLabel(index), legCount, first, second, leg.saved(),
                leg.mode(), leg.revision(), telemetryLabel(leg.telemetry()), rows, leg.warnings(), leg.legPoints(),
                board.total(), chatLine);
    }

    private static PageRow pageRow(LegView leg, Row row) {
        var shift = row.source() == LiveSource.NO_SENDER && row.entered() != null && row.position() != null
                && !row.entered().equals(row.position()) ? "P" + row.entered() + " → P" + row.position() : null;
        boolean stale = leg.telemetry() != null && leg.telemetry().staleDrivers().contains(row.driverId());
        boolean editable = !leg.saved() && !leg.telemetryFixed().contains(row.driverId());
        return new PageRow(row.driverId(), row.psnId(), row.teamShortName(), row.position(), row.outcome(),
                sourceLabel(row.source(), stale), shift, row.qualiPosition(), row.fastestLap(), row.points(), editable);
    }

    private static String sourceLabel(LiveSource source, boolean stale) {
        if (source == null) return "result";
        return switch (source) {
            case TELEMETRY -> stale ? "telemetry · stale" : "telemetry";
            case NO_SENDER -> "no sender";
            case MANUAL -> "manual";
        };
    }

    private String telemetryLabel(Telemetry telemetry) {
        if (telemetry == null) return "No telemetry";
        long seconds = Math.max(0, Duration.between(telemetry.at(), clock.instant()).toSeconds());
        return "Telemetry " + seconds + " s ago" + (telemetry.stale() ? " · stale" : "");
    }
}
