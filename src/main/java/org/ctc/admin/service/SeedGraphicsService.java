package org.ctc.admin.service;

import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;
import lombok.RequiredArgsConstructor;
import org.ctc.admin.service.BroadcastGraphicStore.Kind;
import org.ctc.domain.exception.EntityNotFoundException;
import org.ctc.domain.model.Race;
import org.ctc.domain.model.TieBreakRule;
import org.ctc.domain.repository.PlayoffRepository;
import org.ctc.domain.service.FileStorageService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Finds the stored graphics of a bracket, which keep the seeds they were generated with. */
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class SeedGraphicsService {

	private static final List<String> RACE_GRAPHICS = List.of("overlay", "settings", "lineup", "results", "provisional");

	private final PlayoffRepository playoffs;
	private final FileStorageService storage;
	private final BroadcastGraphicStore broadcasts;

	/** The rounds and matches with files, in the order of the bracket, like "Semifinal 1 (overlay, settings)". */
	public List<String> stored(UUID playoffId) {
		var playoff = playoffs.findById(playoffId).orElseThrow(() -> new EntityNotFoundException("Playoff", playoffId));
		var names = new ArrayList<String>();
		for (var round : playoff.getRounds()) {
			if (Stream.of(Kind.values()).anyMatch(kind -> broadcasts.round(round.getId(), kind).isPresent())) names.add(round.getLabel() + " (round graphics)");
			for (var matchup : round.getMatchups()) {
				for (var race : TieBreakRule.ordered(matchup.getRaces())) {
					var files = RACE_GRAPHICS.stream().filter(name -> exists(race, name)).toList();
					if (!files.isEmpty()) names.add(race.getMatchday().getLabel() + " (" + String.join(", ", files) + ")");
				}
			}
		}
		return names;
	}

	/** The sentence to add to a message about new numbers, empty without stored graphics. */
	public String sentence(UUID playoffId) {
		var names = stored(playoffId);
		return names.isEmpty() ? "" : ". These graphics keep the seeds they were generated with, so generate them again if a number changed: "
				+ String.join("; ", names);
	}

	private boolean exists(Race race, String name) {
		return Files.isRegularFile(storage.resolve("/uploads/races/" + race.getId() + "/" + name + ".png"));
	}
}
