package org.ctc.dataimport;

import static org.springframework.util.StringUtils.hasText;

import java.io.IOException;
import java.util.*;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.ctc.dataimport.exception.GoogleApiException;
import org.ctc.dataimport.exception.ImportRejectedException;
import org.ctc.domain.exception.BusinessRuleException;
import org.ctc.domain.exception.ValidationException;
import org.ctc.domain.service.SeasonManagementService;
import org.ctc.domain.service.SeasonPhaseService;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

@Slf4j
@Controller
@RequestMapping("/admin/import")
@RequiredArgsConstructor
public class CsvImportController {

	private final CsvImportService csvImportService;
	private final GoogleSheetsService googleSheetsService;
	private final ScorecardParser scorecardParser;
	private final SeasonManagementService seasonManagementService;
	private final SeasonPhaseService seasonPhaseService;

	@GetMapping
	public String showImportForm(Model model) {
		addCommonAttributes(model);
		return "admin/import";
	}

	@PostMapping("/preview")
	public String preview(@RequestParam("file") MultipartFile file,
	                      @RequestParam UUID seasonId,
	                      @RequestParam(required = false) String matchdayLabel,
	                      @RequestParam(required = false) UUID matchdayId,
	                      @RequestParam(required = false) UUID playoffMatchupId,
	                      Model model) {
		try {
			var metadata = new CsvImportService.ImportMetadata(seasonId, matchdayLabel, null, null, playoffMatchupId, matchdayId);
			var preview = csvImportService.parseAndPreview(file.getInputStream(), metadata);

			model.addAttribute("preview", preview);
			addTarget(model, List.of(preview));
			model.addAttribute("metadata", metadata);
			seasonManagementService.findByIdOptional(seasonId).ifPresent(s -> model.addAttribute("seasonDisplayLabel", s.getDisplayLabel()));
			model.addAttribute("source", "csv");
			addMatchdayName(model, metadata);
			addCommonAttributes(model);
			return "admin/import-preview";
		} catch (IOException | IllegalArgumentException | IllegalStateException e) {
			log.error("Error parsing CSV", e);
			addCommonAttributes(model);
			model.addAttribute("errorMessage",
					"Error reading CSV — check the file format and try again. See the server log for details.");
			return "admin/import";
		}
	}

	@PostMapping("/preview-sheet")
	public String previewSheet(@RequestParam String sheetUrl,
	                           @RequestParam UUID seasonId,
	                           @RequestParam(required = false) String matchdayLabel,
	                           @RequestParam(required = false) UUID matchdayId,
	                           @RequestParam(required = false) UUID playoffMatchupId,
	                           Model model) {
		try {
			var spreadsheetId = googleSheetsService.extractSpreadsheetId(sheetUrl);
			var sheetNames = googleSheetsService.getSheetNames(spreadsheetId);
			var raceSheets = googleSheetsService.filterRaceSheets(sheetNames);

			if (raceSheets.isEmpty()) {
				addCommonAttributes(model);
				model.addAttribute("errorMessage", "No usable sheets found in spreadsheet (all sheets appear to be summary/overall sheets)");
				return "admin/import";
			}

			var metadata = new CsvImportService.ImportMetadata(seasonId, matchdayLabel, null, null, playoffMatchupId, matchdayId);

			// Read all race sheet data
			var sheetDataMap = new java.util.HashMap<String, java.util.List<java.util.List<Object>>>();
			for (String raceName : raceSheets) {
				var data = googleSheetsService.readRangeFromSheet(spreadsheetId, raceName, "A:H");
				sheetDataMap.put(raceName, data);
			}

			// Parse multiple races
			var previews = scorecardParser.parseMultipleRaces(sheetDataMap, raceSheets, metadata);

			if (previews.isEmpty()) {
				addCommonAttributes(model);
				model.addAttribute("errorMessage", "Unable to parse any race sheets from the spreadsheet");
				return "admin/import";
			}

			model.addAttribute("previews", previews);
			addTarget(model, previews);
			model.addAttribute("raceSheetNames", raceSheets);
			model.addAttribute("isMultiRace", raceSheets.size() > 1);
			model.addAttribute("metadata", metadata);
			seasonManagementService.findByIdOptional(seasonId).ifPresent(s -> model.addAttribute("seasonDisplayLabel", s.getDisplayLabel()));
			model.addAttribute("source", "sheet");
			model.addAttribute("sheetUrl", sheetUrl);
			addMatchdayName(model, metadata);
			addCommonAttributes(model);
			return "admin/import-preview";
		} catch (GoogleApiException e) {
			var error = GoogleSheetError.of(e, "CSV import preview-sheet");
			addCommonAttributes(model);
			model.addAttribute("errorMessage", error.message());
			model.addAttribute("errorCategory", error.category());
			return "admin/import";
		} catch (IllegalArgumentException e) {
			log.error("Invalid Google Sheet URL during CSV import preview-sheet", e);
			addCommonAttributes(model);
			model.addAttribute("errorMessage", "Invalid Google Sheet URL");
			return "admin/import";
		} catch (IllegalStateException e) {
			log.error("Error reading Google Sheet during CSV import preview-sheet", e);
			addCommonAttributes(model);
			model.addAttribute("errorMessage", "Error reading Google Sheet");
			return "admin/import";
		}
	}

	@PostMapping("/execute")
	public String execute(@RequestParam UUID seasonId,
	                      @RequestParam(required = false) String matchdayLabel,
	                      @RequestParam(required = false) UUID matchdayId,
	                      @RequestParam(required = false) UUID playoffMatchupId,
	                      @RequestParam(required = false, defaultValue = "csv") String source,
	                      @RequestParam(required = false) String sheetUrl,
	                      @RequestParam(required = false) MultipartFile file,
	                      @RequestParam(required = false, defaultValue = "false") boolean overwrite,
	                      @RequestParam(required = false) String shownState,
	                      @RequestParam(required = false) org.springframework.util.MultiValueMap<String, String> allParams,
	                      RedirectAttributes redirectAttributes) {
		try {
			var metadata = new CsvImportService.ImportMetadata(seasonId, matchdayLabel, null, null, playoffMatchupId, matchdayId);

			// Re-parse from original source
			var previews = new ArrayList<CsvImportService.ImportPreview>();
			if ("sheet".equals(source) && hasText(sheetUrl)) {
				var spreadsheetId = googleSheetsService.extractSpreadsheetId(sheetUrl);
				var sheetNames = googleSheetsService.getSheetNames(spreadsheetId);
				var raceSheets = googleSheetsService.filterRaceSheets(sheetNames);

				if (raceSheets.isEmpty()) {
					redirectAttributes.addFlashAttribute("errorMessage",
							"No race sheets found in spreadsheet");
					return "redirect:/admin/import";
				}

				// Read all race sheet data
				var sheetDataMap = new HashMap<String, List<List<Object>>>();
				for (String raceName : raceSheets) {
					var data = googleSheetsService.readRangeFromSheet(spreadsheetId, raceName, "A:H");
					sheetDataMap.put(raceName, data);
				}

				// Parse multiple races
				previews = new ArrayList<>(scorecardParser.parseMultipleRaces(sheetDataMap, raceSheets, metadata));
			} else {
				if (file == null || file.isEmpty()) {
					redirectAttributes.addFlashAttribute("errorMessage", "No CSV file provided");
					return "redirect:/admin/import";
				}
				var preview = csvImportService.parseAndPreview(file.getInputStream(), metadata);
				previews.add(preview);
			}

			if (previews.isEmpty()) {
				redirectAttributes.addFlashAttribute("errorMessage", "Unable to parse any data from the import source");
				return "redirect:/admin/import";
			}

			// Collect confirmed fuzzy matches and new driver decisions (shared across all races)
			Map<String, UUID> confirmedMatches = new HashMap<>();
			Set<String> createNewDrivers = new HashSet<>();

			if (allParams != null) {
				var conflicts = new ArrayList<String>();
				for (var entry : allParams.entrySet()) {
					if (entry.getKey().startsWith("confirm_")) {
						var psnId = entry.getKey().substring("confirm_".length());
						var decisions = Set.copyOf(entry.getValue());
						if (decisions.size() != 1) {
							conflicts.add(psnId);
							continue;
						}
						var decision = decisions.iterator().next();
						if ("new".equals(decision)) {
							createNewDrivers.add(psnId);
						} else if (!decision.isBlank()) {
							confirmedMatches.put(psnId, UUID.fromString(decision));
						}
					}
				}
				if (!conflicts.isEmpty()) {
					throw new ImportRejectedException(conflicts.stream()
							.map(psnId -> "Choose one assignment for " + psnId + " in every race").toList());
				}
			}

			// Execute import for all races (handles multi-race reuse of matches correctly)
			var cumulativeResult = csvImportService.executeImport(previews, new CsvImportService.ImportDecisions(
					confirmedMatches, createNewDrivers, chosenRaces(allParams), overwrite, shownState));

			var msg = "Import successful: " + cumulativeResult.getImportedRaces().size() + " races, " +
					cumulativeResult.getNewDriversCreated() + " new drivers";
			if (cumulativeResult.getLineupCount() > 0) {
				msg += ", " + cumulativeResult.getLineupCount() + " lineup entries";
			}
			redirectAttributes.addFlashAttribute("successMessage", msg);
		} catch (ImportRejectedException e) {
			redirectAttributes.addFlashAttribute("errorMessage",
					"Import rejected, nothing was imported: " + String.join("; ", e.getErrors()));
		} catch (GoogleApiException e) {
			var error = GoogleSheetError.of(e, "CSV import execute");
			redirectAttributes.addFlashAttribute("errorMessage", error.message());
			redirectAttributes.addFlashAttribute("errorCategory", error.category());
		} catch (BusinessRuleException | ValidationException e) {
			log.error("Error executing CSV import", e);
			redirectAttributes.addFlashAttribute("errorMessage", "Import failed: " + e.getMessage());
		} catch (IllegalArgumentException e) {
			log.error("Invalid argument during CSV import execute", e);
			redirectAttributes.addFlashAttribute("errorMessage", "Import failed due to invalid input. See server logs for details.");
		} catch (DataIntegrityViolationException e) {
			log.error("CSV import hit DB constraint — transaction rolled back, no rows inserted", e);
			redirectAttributes.addFlashAttribute("errorMessage",
					"Import failed due to a database constraint. Nothing was imported. See server logs for details.");
		} catch (IllegalStateException | IOException | DataAccessException e) {
			log.error("Error executing CSV import", e);
			redirectAttributes.addFlashAttribute("errorMessage", "Import failed due to an internal error. See server logs for details.");
		}
		return "redirect:/admin/import";
	}

	/** The race per scorecard, sent as {@code race_<index>}. */
	private static Map<Integer, String> chosenRaces(org.springframework.util.MultiValueMap<String, String> params) {
		var races = new HashMap<Integer, String>();
		if (params != null) {
			params.toSingleValueMap().forEach((name, value) -> {
				if (name.matches("race_\\d{1,3}")) races.put(Integer.valueOf(name.substring("race_".length())), value);
			});
		}
		return races;
	}

	private void addTarget(Model model, List<CsvImportService.ImportPreview> previews) {
		model.addAttribute("replacesResults", false);
		if (previews.stream().anyMatch(CsvImportService.ImportPreview::hasErrors)) {
			model.addAttribute("importBlocked", true);
			return;
		}
		try {
			var target = csvImportService.inspectTarget(previews);
			model.addAttribute("importTarget", target);
			model.addAttribute("replacesResults", target.replacesResults());
			model.addAttribute("importBlocked", false);
		} catch (ImportRejectedException e) {
			model.addAttribute("rejections", e.getErrors());
			model.addAttribute("importBlocked", true);
		} catch (BusinessRuleException | ValidationException e) {
			model.addAttribute("rejections", List.of(e.getMessage()));
			model.addAttribute("importBlocked", true);
		}
	}

	private void addMatchdayName(Model model, CsvImportService.ImportMetadata metadata) {
		if (metadata.namesOnlyMatchup()) {
			csvImportService.getMatchupLabel(metadata.playoffMatchupId()).ifPresent(label -> model.addAttribute("matchupName", label));
		}
		if (metadata.hasMatchdayId()) {
			csvImportService.getMatchdayLabel(metadata.matchdayId())
					.ifPresent(label -> model.addAttribute("matchdayName", label));
		}
	}

	private void addCommonAttributes(Model model) {
		model.addAttribute("groupSeasonIds", seasonPhaseService.findSeasonIdsWithGroups());
		model.addAttribute("seasons", csvImportService.getAllSeasons());
		model.addAttribute("sheetsAvailable", googleSheetsService.isAvailable());
		model.addAttribute("playoffMatchups", csvImportService.getPlayoffMatchups());
	}
}
