package org.ctc.admin.controller;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.HashSet;
import java.util.UUID;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.ctc.admin.service.MatchdayTeamCardService;
import org.ctc.admin.service.TeamCardService;
import org.ctc.domain.model.Season;
import org.ctc.domain.model.SeasonTeam;
import org.ctc.domain.service.PowerRankingService;
import org.ctc.domain.service.SeasonManagementService;
import org.ctc.domain.service.TeamManagementService;
import org.ctc.domain.service.TeamCardFiles;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

@Slf4j
@Controller
@RequestMapping("/admin/tools/team-cards")
@RequiredArgsConstructor
public class TeamCardController {

	private final SeasonManagementService seasonManagementService;
	private final TeamManagementService teamManagementService;
	private final TeamCardService teamCardService;
	private final MatchdayTeamCardService matchdayTeamCards;
	private final PowerRankingService powerRankings;

	@Value("${app.upload-dir:uploads}")
	private String uploadDir;

	@GetMapping
	public String index(@RequestParam(required = false) UUID seasonId,
	                    @RequestParam(required = false) UUID matchdayId, Model model) {
		var seasons = seasonManagementService.findAll();
		var activeSeason = seasonId != null
				? seasonManagementService.findByIdOptional(seasonId).orElse(null)
				: seasons.stream().filter(Season::isActive).findFirst().orElse(null);

		if (activeSeason != null) {
			var seasonTeams = teamManagementService.findSeasonTeamsBySeasonId(activeSeason.getId());
			var ratings = powerRankings.currentRatings(activeSeason);
			var cardStates = seasonTeams.stream().map(st -> new CardState(
					st,
					ratings.get(st.getId()),
					teamCardService.cardExists(st),
					teamCardService.getCardPath(st),
					teamCardService.lacksStatsBackground(st)
			)).toList();
			model.addAttribute("season", activeSeason);
			model.addAttribute("cardStates", cardStates);
			model.addAttribute("missingStatsBackgrounds", cardStates.stream().filter(CardState::lacksStatsBackground).count());
			var choices = matchdayTeamCards.choices(activeSeason);
			model.addAttribute("matchdayChoices", choices);
			// The form still sends the matchday of the previous season after a season change.
			var selected = choices.stream().filter(choice -> choice.id().equals(matchdayId)).findFirst().orElse(null);
			if (selected != null) {
				model.addAttribute("selectedMatchday", selected);
				model.addAttribute("matchdayCards", matchdayTeamCards.cards(activeSeason, matchdayTeamCards.find(activeSeason, selected.id())));
			}
		}

		model.addAttribute("seasons", seasons);
		model.addAttribute("selectedSeasonId", activeSeason != null ? activeSeason.getId() : null);
		return "admin/team-cards";
	}

	@PostMapping("/generate/{seasonTeamId}")
	public String generate(@PathVariable UUID seasonTeamId, RedirectAttributes redirectAttributes) {
		var seasonTeam = teamManagementService.findSeasonTeamById(seasonTeamId);
		try {
			teamCardService.generateWithStatsBackground(seasonTeam);
			redirectAttributes.addFlashAttribute("successMessage",
					"Card generated: " + seasonTeam.getTeam().getShortName());
		} catch (IOException | RuntimeException e) {
			log.error("Card generation failed for {}", seasonTeam.getTeam().getShortName(), e);
			redirectAttributes.addFlashAttribute("errorMessage",
					"Generation failed: " + e.getMessage());
		}
		return "redirect:/admin/tools/team-cards?seasonId=" + seasonTeam.getSeason().getId();
	}

	@PostMapping("/generate-all")
	public String generateAll(@RequestParam UUID seasonId, RedirectAttributes redirectAttributes) {
		var season = seasonManagementService.findById(seasonId);
		try {
			var paths = teamCardService.generateAllCards(season);
			redirectAttributes.addFlashAttribute("successMessage",
					paths.size() + " cards generated");
		} catch (IOException | RuntimeException e) {
			log.error("Batch card generation failed for season {}", season.getName(), e);
			redirectAttributes.addFlashAttribute("errorMessage",
					"Generation failed: " + e.getMessage());
		}
		return "redirect:/admin/tools/team-cards?seasonId=" + seasonId;
	}

	@GetMapping("/download/{seasonTeamId}")
	public ResponseEntity<Resource> download(@PathVariable UUID seasonTeamId) {
		var seasonTeam = teamManagementService.findSeasonTeamById(seasonTeamId);
		String cardPath = teamCardService.getCardPath(seasonTeam);
		Path file = Paths.get(uploadDir).toAbsolutePath().normalize()
				.resolve(cardPath.substring("/uploads/".length()));

		if (!Files.exists(file)) {
			return ResponseEntity.notFound().build();
		}

		return attachment(new FileSystemResource(file), MediaType.IMAGE_PNG, TeamCardFiles.fileName(seasonTeam) + "-card.png");
	}

	@GetMapping("/matchday/{matchdayId}/{seasonTeamId}")
	public ResponseEntity<byte[]> downloadForMatchday(@PathVariable UUID matchdayId, @PathVariable UUID seasonTeamId) throws IOException {
		var seasonTeam = teamManagementService.findSeasonTeamById(seasonTeamId);
		byte[] png = matchdayTeamCards.card(seasonTeam, matchdayId);
		return attachment(png, MediaType.IMAGE_PNG, TeamCardFiles.fileName(seasonTeam) + "-card.png");
	}

	@GetMapping("/matchday/{matchdayId}/download-all")
	public ResponseEntity<byte[]> downloadAllForMatchday(@PathVariable UUID matchdayId, @RequestParam UUID seasonId) throws IOException {
		var season = seasonManagementService.findById(seasonId);
		var label = matchdayTeamCards.find(season, matchdayId).getLabel();
		byte[] zip = matchdayTeamCards.zip(season, matchdayId);
		return attachment(zip, MediaType.APPLICATION_OCTET_STREAM,
				"team-cards-" + (season.getName() + "-before-" + label).replaceAll("[^a-zA-Z0-9-]", "_") + ".zip");
	}

	private static <T> ResponseEntity<T> attachment(T content, MediaType type, String filename) {
		return ResponseEntity.ok().contentType(type).cacheControl(CacheControl.noStore())
				.header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment().filename(filename).build().toString())
				.body(content);
	}

	@GetMapping("/download-all")
	public ResponseEntity<byte[]> downloadAll(@RequestParam UUID seasonId) throws IOException {
		var seasonTeams = teamManagementService.findSeasonTeamsBySeasonId(seasonId);
		var baos = new ByteArrayOutputStream();
		// Teams whose short names give the same file name share one stored card.
		var written = new HashSet<String>();

		try (var zip = new ZipOutputStream(baos)) {
			for (var st : seasonTeams) {
				String cardPath = teamCardService.getCardPath(st);
				Path file = Paths.get(uploadDir).toAbsolutePath().normalize()
						.resolve(cardPath.substring("/uploads/".length()));
				String entryName = TeamCardFiles.fileName(st) + "-card.png";
				if (Files.exists(file) && written.add(entryName)) {
					zip.putNextEntry(new ZipEntry(entryName));
					Files.copy(file, zip);
					zip.closeEntry();
				}
			}
		}

		var season = seasonManagementService.findById(seasonId);
		return attachment(baos.toByteArray(), MediaType.APPLICATION_OCTET_STREAM,
				"team-cards-" + season.getName().replaceAll("[^a-zA-Z0-9-]", "_") + ".zip");
	}

	public record CardState(SeasonTeam seasonTeam, Integer rating, boolean exists, String cardPath, boolean lacksStatsBackground) {
	}
}
