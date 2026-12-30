package org.ctc.dataimport;

import static org.ctc.util.LogSanitizer.sanitize;
import static org.springframework.util.StringUtils.hasText;

import java.util.*;
import java.util.regex.Pattern;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.ctc.dataimport.DriverMatchingService.MatchResult;
import org.ctc.dataimport.DriverMatchingService.MatchType;
import org.ctc.dataimport.exception.GoogleApiException;
import org.ctc.domain.exception.BusinessRuleException;
import org.ctc.domain.model.Driver;
import org.ctc.domain.model.PhaseLayout;
import org.ctc.domain.model.PhaseType;
import org.ctc.domain.model.Season;
import org.ctc.domain.model.SeasonDriver;
import org.ctc.domain.model.SeasonPhase;
import org.ctc.domain.model.Team;
import org.ctc.domain.repository.DriverRepository;
import org.ctc.domain.repository.PhaseTeamRepository;
import org.ctc.domain.repository.SeasonDriverRepository;
import org.ctc.domain.repository.SeasonRepository;
import org.ctc.domain.repository.TeamRepository;
import org.ctc.domain.service.DriverOrganisationRule;
import org.ctc.domain.service.DriverService;
import org.ctc.domain.service.DriverTransferService;
import org.ctc.domain.service.SeasonManagementService;
import org.ctc.domain.service.SeasonPhaseService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Preview service for bulk driver import from Google Sheets.
 * Given a sheet URL, fetches year-numbered tabs, categorizes every data row
 * into one of six buckets, and returns a typed DriverSheetImportPreview.
 * No DB writes — idempotent and safe to call multiple times.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class DriverSheetImportService {

    private static final int MAX_NAME_LENGTH = 255;
    private static final Pattern ALIAS_HEADER = Pattern.compile("\\balt\\b|\\balias|\\balternativ", Pattern.CASE_INSENSITIVE);
    private static final Pattern NICKNAME_HEADER = Pattern.compile("nickname|discord", Pattern.CASE_INSENSITIVE);
    // Accept legacy ^\d{4}$ AND new ^\d{4}_S\d+$ patterns.
    // group(1) = year (always present); group(2) = seasonNum (null for legacy form)
    private static final Pattern YEAR_TAB_PATTERN = Pattern.compile("^(\\d{4})(?:_S(\\d+))?$");

    private final GoogleSheetsService googleSheetsService;
    private final DriverMatchingService driverMatchingService;
    private final SeasonRepository seasonRepository;
    private final TeamRepository teamRepository;
    private final SeasonDriverRepository seasonDriverRepository;
    private final DriverRepository driverRepository;
    private final SeasonManagementService seasonManagementService;
    private final SeasonPhaseService seasonPhaseService;
    private final PhaseTeamRepository phaseTeamRepository;
    private final DriverTransferService transfers;
    private final DriverOrganisationRule organisations;
    private final DriverService driverService;

    /**
     * Builds a preview of all year-numbered tabs in the given Google Sheet.
     * Only tabs whose name matches {@code ^(\d{4})(?:_S(\d+))?$} are included.
     * Every data row (after the header) is categorized into exactly one of
     * six buckets via the priority order: BLANK_PSN → BLANK_TEAM → UNKNOWN_TEAM
     * → DUPLICATE_IN_TAB → FUZZY_SUGGESTION → EXACT/NEW_ASSIGNMENT/UNCHANGED → NEW_DRIVER.
     *
     * @param sheetUrl Google Sheets URL or bare spreadsheet ID
     * @return typed preview — no DB writes performed
     * @throws GoogleApiException if the Google Sheets API call fails — the concrete
     *   instance is always one of the 4 sealed subtypes; callers catch each typed
     *   branch and add a defensive catch for the base to satisfy javac.
     */
    @Transactional(readOnly = true)
    public DriverSheetImportPreview preview(String sheetUrl) throws GoogleApiException {
        String spreadsheetId = googleSheetsService.extractSpreadsheetId(sheetUrl);
        log.info("Building driver sheet import preview for spreadsheet {}", sanitize(spreadsheetId));

        List<String> allTabs = googleSheetsService.getSheetNames(spreadsheetId);
        List<String> yearTabs = allTabs.stream()
                .filter(name -> YEAR_TAB_PATTERN.matcher(name).matches())
                // Sort by year extracted from regex group(1); legacy 4-digit names still sort correctly.
                .sorted(Comparator.comparingInt(DriverSheetImportService::parseYearFromTabName))
                .toList();

        log.debug("Found {} year-numbered tabs: {}", yearTabs.size(), yearTabs);

        List<TabPreview> tabPreviews = new ArrayList<>();
        for (String tabName : yearTabs) {
            tabPreviews.add(buildTabPreview(spreadsheetId, tabName));
        }

        return new DriverSheetImportPreview(tabPreviews);
    }

    /**
     * Executes a transactional bulk driver import from the given Google Sheet.
     * Re-fetches the preview inside the transaction, then walks all tabs and
     * rows, applying skip/accept decisions from {@code allParams}.
     *
     * @param sheetUrl  Google Sheets URL or bare spreadsheet ID
     * @param allParams form parameters from the execute POST: seasonId_&lt;tabName&gt;,
     *                  skip_&lt;psnId&gt;_&lt;tabName&gt;, accept_&lt;psnId&gt;_&lt;tabName&gt;=&lt;driverUUID&gt;.
     *                  tabName is the raw sheet-tab name (legacy "2024" or new "2025_S2").
     * @return accumulated result counters
     */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public ExecuteResult execute(String sheetUrl, Map<String, String> allParams) throws GoogleApiException {
        log.info("Executing driver sheet import: sheetUrl={}", sanitize(sheetUrl));
        if (allParams == null) {
            allParams = Map.of();
        }
        DriverSheetImportPreview fullPreview = this.preview(sheetUrl);

        // Several tabs lock their seasons in one order, like every cross-season writer.
        var seasonIds = new TreeSet<UUID>();
        for (TabPreview tab : fullPreview.tabPreviews()) {
            String chosen = allParams.get("seasonId_" + tab.tabName());
            if (hasText(chosen)) seasonIds.add(UUID.fromString(chosen));
        }
        seasonIds.forEach(seasonRepository::findByIdForUpdate);

        ExecuteResult result = new ExecuteResult();
        Map<String, Driver> crossTabCreatedDrivers = new HashMap<>();
        var run = new Run(result, newestNicknames(fullPreview, allParams), new HashSet<>());

        for (TabPreview tab : fullPreview.tabPreviews()) {
            String seasonIdStr = allParams.get("seasonId_" + tab.tabName());
            if (!hasText(seasonIdStr)) {
                result.addSkippedTab(tab.tabName());
                continue;
            }
            Season season = seasonRepository
                    .findById(UUID.fromString(seasonIdStr))
                    .orElseThrow(() -> new IllegalArgumentException("Season not found: " + seasonIdStr));
            SeasonPhase regularPhase = seasonPhaseService
                    .findByType(season.getId(), PhaseType.REGULAR)
                    .orElse(null);

            // NEW_DRIVER rows
            for (NewDriverRow row : tab.newDrivers()) {
                Driver driver = findOrCreate(row.psnId(), run);
                Team team = resolveTeamByShortName(row.teamShortName(), regularPhase)
                        .orElseThrow(() -> new IllegalArgumentException("Team not found: " + row.teamShortName()));
                assign(season, driver, team, row.psnId(), tab, result);
                applyProfile(driver, row.psnId(), tab, run);
            }

            // NEW_ASSIGNMENT rows
            for (NewAssignmentRow row : tab.newAssignments()) {
                Driver driver = crossTabCreatedDrivers.computeIfAbsent(row.psnId(),
                        psnId -> driverRepository.findById(row.existingDriverId())
                                .orElseThrow(() -> new IllegalArgumentException("Driver not found: " + row.existingDriverId())));
                Team team = resolveTeamByShortName(row.teamShortName(), regularPhase)
                        .orElseThrow(() -> new IllegalArgumentException("Team not found: " + row.teamShortName()));
                assign(season, driver, team, row.psnId(), tab, result);
                applyProfile(driver, row.psnId(), tab, run);
            }

            // CONFLICT rows
            for (ConflictRow row : tab.conflicts()) {
                String skipKey = "skip_" + row.psnId() + "_" + tab.tabName();
                if ("on".equals(allParams.get(skipKey))) {
                    result.incrementConflictsSkipped();
                } else {
                    Team newTeam = resolveTeamByShortName(row.sheetTeamShortName(), regularPhase)
                            .orElseThrow(() -> new IllegalArgumentException("Team not found: " + row.sheetTeamShortName()));
                    var current = seasonDriverRepository.findBySeasonIdAndDriverId(season.getId(), row.existingDriverId());
                    if (current.isEmpty()) {
                        Driver driver = driverRepository.findById(row.existingDriverId())
                                .orElseThrow(() -> new IllegalArgumentException("Driver not found: " + row.existingDriverId()));
                        assign(season, driver, newTeam, row.psnId(), tab, result);
                    } else if (!current.get().getTeam().getId().equals(newTeam.getId())) {
                        // A refusal thrown by the transfer would roll back the whole import.
                        var refusal = transfers.refusal(current.get(), newTeam);
                        if (refusal.isPresent()) {
                            result.addConflictNotApplied(stays(row.psnId(), current.get(), tab, newTeam) + ": " + refusal.get());
                        } else {
                            transfers.transfer(current.get(), newTeam, true);
                            result.incrementConflictsOverwritten();
                        }
                    } else {
                        result.addUnchanged(1);
                    }
                }
            }

            // FUZZY_SUGGESTION rows
            for (FuzzySuggestionRow row : tab.fuzzySuggestions()) {
                String acceptKey = "accept_" + row.psnId() + "_" + tab.tabName();
                String acceptValue = allParams.get(acceptKey);
                Driver driver;
                if (hasText(acceptValue)) {
                    UUID suggestedDriverId = UUID.fromString(acceptValue);
                    // Use a tab-scoped cache key for the accept path so that different tabs
                    // can independently accept different drivers for the same sheet PSN.
                    driver = crossTabCreatedDrivers.computeIfAbsent(row.psnId() + "_accept_" + tab.tabName(),
                            ignored -> driverRepository.findById(suggestedDriverId)
                                    .orElseThrow(() -> new IllegalArgumentException("Driver not found: " + suggestedDriverId)));
                } else {
                    driver = findOrCreate(row.psnId(), run);
                }
                Team team = resolveTeamByShortName(row.teamShortName(), regularPhase)
                        .orElseThrow(() -> new IllegalArgumentException("Team not found: " + row.teamShortName()));
                assign(season, driver, team, row.psnId(), tab, result);
                applyProfile(driver, row.psnId(), tab, run);
            }

            // UNCHANGED rows were classified against the suggested season; another chosen season may lack them.
            if (season.getId().equals(tab.suggestedSeasonId())) {
                result.addUnchanged(tab.unchanged().size());
            } else {
                for (UnchangedRow row : tab.unchanged()) {
                    Driver driver = driverRepository.findById(row.existingDriverId())
                            .orElseThrow(() -> new IllegalArgumentException("Driver not found: " + row.existingDriverId()));
                    Team team = resolveTeamByShortName(row.teamShortName(), regularPhase)
                            .orElseThrow(() -> new IllegalArgumentException("Team not found: " + row.teamShortName()));
                    assign(season, driver, team, row.psnId(), tab, result);
                }
            }

            // Registered drivers may still lack a nickname or alias; a skipped conflict changes nothing.
            var known = new LinkedHashMap<String, UUID>();
            for (var row : tab.conflicts()) {
                if (!"on".equals(allParams.get("skip_" + row.psnId() + "_" + tab.tabName()))) {
                    known.put(row.psnId(), row.existingDriverId());
                }
            }
            tab.unchanged().forEach(row -> known.put(row.psnId(), row.existingDriverId()));
            known.forEach((psnId, driverId) -> driverRepository.findById(driverId)
                    .ifPresent(driver -> applyProfile(driver, psnId, tab, run)));

            // ERRORS (never imported)
            result.addErrors(tab.errors().size());

            log.debug("After tab {}: cumulative new drivers={}, cumulative new assignments={}",
                    tab.tabName(), result.getNewDriversCount(), result.getNewAssignmentsCount());
        }

        return result;
    }

    /**
     * Registers the driver unless he is bound to another organisation; an existing registration with another team stays,
     * because the preview never showed that conflict.
     */
    private void assign(Season season, Driver driver, Team team, String sheetPsnId, TabPreview tab, ExecuteResult result) {
        var current = seasonDriverRepository.findBySeasonIdAndDriverId(season.getId(), driver.getId());
        if (current.isEmpty()) {
            organisations.registrationRefusal(season, driver, team).ifPresentOrElse(
                    reason -> result.addConflictNotApplied("%s is not registered (tab %s says %s): %s".formatted(
                            sheetPsnId, tab.tabName(), team.getShortName(), reason)),
                    () -> {
                        seasonDriverRepository.save(new SeasonDriver(season, driver, team));
                        result.incrementNewAssignments();
                    });
        } else if (current.get().getTeam().getId().equals(team.getId())) {
            result.addUnchanged(1);
        } else {
            result.addConflictNotApplied(stays(sheetPsnId, current.get(), tab, team));
        }
    }

    private static String stays(String sheetPsnId, SeasonDriver current, TabPreview tab, Team team) {
        return "%s stays with %s (tab %s says %s)".formatted(
                sheetPsnId, current.getTeam().getShortName(), tab.tabName(), team.getShortName());
    }

    private TabPreview buildTabPreview(String spreadsheetId, String tabName) throws GoogleApiException {
        // Parse tab name via union pattern; group(2) is null for legacy form. The upstream
        // filter in preview() already proved the name matches the pattern — if a future
        // refactor breaks that invariant the helper throws loudly instead of failing later
        // with `IllegalStateException: No match found` from group().
        var matcher = matchTabPattern(tabName);
        int year = Integer.parseInt(matcher.group(1));
        Integer number = matcher.group(2) == null ? null : Integer.parseInt(matcher.group(2));

        // Resolve season via SeasonManagementService.findUnique.
        UUID suggestedSeasonId;
        String ambiguousReason;
        try {
            Optional<Season> resolved = number != null
                    ? seasonManagementService.findUnique(year, number)
                    : seasonManagementService.findUnique(year);
            if (resolved.isPresent()) {
                suggestedSeasonId = resolved.get().getId();
                ambiguousReason = null;
            } else {
                suggestedSeasonId = null;
                ambiguousReason = number != null
                        ? "No season found for (" + year + ", " + number + ")"
                        : "No season found for year " + year;
            }
        } catch (BusinessRuleException ex) {
            // Multi-hit → surface as ambiguousReason (NOT a 5xx).
            suggestedSeasonId = null;
            ambiguousReason = ex.getMessage();
        }

        SeasonPhase regularPhase = suggestedSeasonId != null
                ? seasonPhaseService.findByType(suggestedSeasonId, PhaseType.REGULAR).orElse(null)
                : null;
        boolean usesGroups = regularPhase != null && regularPhase.getLayout() == PhaseLayout.GROUPS;

        List<List<Object>> rows = googleSheetsService.readRangeFromSheet(spreadsheetId, tabName, "A:D");

        List<NewDriverRow> newDrivers = new ArrayList<>();
        List<NewAssignmentRow> newAssignments = new ArrayList<>();
        List<ConflictRow> conflicts = new ArrayList<>();
        List<FuzzySuggestionRow> fuzzySuggestions = new ArrayList<>();
        List<UnchangedRow> unchanged = new ArrayList<>();
        List<ErrorRow> errors = new ArrayList<>();

        var columns = ProfileColumns.of(rows);
        Map<String, SheetProfile> profiles = new HashMap<>();

        // Track PSNs seen in this tab for DUPLICATE_IN_TAB detection.
        Set<String> seenPsnIds = new LinkedHashSet<>();

        // Skip header row (row index 0); process data rows from index 1
        boolean headerSkipped = false;
        for (List<Object> row : rows) {
            if (!headerSkipped) {
                headerSkipped = true;
                continue;
            }

            String rawPsnId = cellToString(row, 0);
            String rawTeamCode = cellToString(row, 2);

            // Step 1: Blank PSN
            if (!hasText(rawPsnId)) {
                errors.add(new ErrorRow(rawPsnId, rawTeamCode, ErrorReason.BLANK_PSN_ID));
                continue;
            }

            // Step 2: Blank team code
            if (!hasText(rawTeamCode)) {
                errors.add(new ErrorRow(rawPsnId, rawTeamCode, ErrorReason.BLANK_TEAM_CODE));
                continue;
            }

            // Step 3: Unknown team short code
            Optional<Team> teamOpt = resolveTeamByShortName(rawTeamCode, regularPhase);
            if (teamOpt.isEmpty()) {
                errors.add(new ErrorRow(rawPsnId, rawTeamCode, ErrorReason.UNKNOWN_TEAM_CODE));
                continue;
            }
            Team team = teamOpt.get();

            // Step 4: Duplicate PSN in tab — first occurrence wins.
            // rawPsnId is already trimmed by cellToString.
            if (!seenPsnIds.add(folded(rawPsnId))) {
                errors.add(new ErrorRow(rawPsnId, rawTeamCode, ErrorReason.DUPLICATE_IN_TAB));
                continue;
            }
            var profile = new SheetProfile(columns.nickname() ? cellToString(row, 1) : "",
                    columns.aliases() ? splitAliases(cellToString(row, 3)) : List.of());
            profiles.put(rawPsnId, profile);

            // Steps 5-7: driver matching via DriverMatchingService.
            MatchResult matchResult = driverMatchingService.findDriver(rawPsnId);
            String matchedAlias = null;
            if (matchResult.type() != MatchType.EXACT) {
                for (var alias : profile.aliases()) {
                    var known = driverMatchingService.findExactDriver(alias);
                    if (known.isPresent()) {
                        matchResult = MatchResult.fuzzy(rawPsnId, known.get(), 1.0);
                        matchedAlias = alias;
                        break;
                    }
                }
            }

            if (matchResult.type() == MatchType.FUZZY) {
                // Step 5: FUZZY_SUGGESTION
                fuzzySuggestions.add(new FuzzySuggestionRow(
                        rawPsnId,
                        matchResult.driver().getId(),
                        matchResult.driver().getPsnId(),
                        matchResult.driver().getNickname(),
                        matchResult.similarity(),
                        rawTeamCode,
                        matchedAlias));
            } else if (matchResult.type() == MatchType.EXACT) {
                // Step 6: EXACT — look up SeasonDriver for UNCHANGED / CONFLICT / NEW_ASSIGNMENT.
                var matchedDriver = matchResult.driver();
                if (suggestedSeasonId != null) {
                    Optional<org.ctc.domain.model.SeasonDriver> sdOpt =
                            seasonDriverRepository.findBySeasonIdAndDriverId(suggestedSeasonId, matchedDriver.getId());
                    if (sdOpt.isPresent()) {
                        var sd = sdOpt.get();
                        if (sd.getTeam().getId().equals(team.getId())) {
                            // Same team → UNCHANGED
                            unchanged.add(new UnchangedRow(rawPsnId, matchedDriver.getId(), sd.getId(),
                                    rawTeamCode));
                        } else {
                            // Different team → CONFLICT
                            conflicts.add(new ConflictRow(
                                    rawPsnId,
                                    matchedDriver.getId(),
                                    sd.getId(),
                                    sd.getTeam().getShortName(),
                                    rawTeamCode));
                        }
                    } else {
                        // No SeasonDriver found → NEW_ASSIGNMENT
                        newAssignments.add(new NewAssignmentRow(rawPsnId, matchedDriver.getId(),
                                rawTeamCode));
                    }
                } else {
                    // No suggested season → treat as NEW_ASSIGNMENT (cannot check SeasonDriver)
                    newAssignments.add(new NewAssignmentRow(rawPsnId, matchedDriver.getId(),
                            rawTeamCode));
                }
            } else {
                // Step 7: MatchType.NONE → NEW_DRIVER
                newDrivers.add(new NewDriverRow(rawPsnId, rawTeamCode));
            }
        }

        log.debug("Tab {}: newDrivers={}, newAssignments={}, conflicts={}, fuzzy={}, unchanged={}, errors={}",
                tabName, newDrivers.size(), newAssignments.size(), conflicts.size(),
                fuzzySuggestions.size(), unchanged.size(), errors.size());

        return new TabPreview(tabName, year, number, suggestedSeasonId, ambiguousReason,
                newDrivers, newAssignments, conflicts, fuzzySuggestions, unchanged, errors, usesGroups, profiles);
    }

    /**
     * Returns a {@link java.util.regex.Matcher} positioned on a successful match against the
     * year-tab pattern. Throws if the name does not match — replaces the previous
     * `matcher.matches();` side-effect call so the precondition is asserted explicitly.
     */
    private static java.util.regex.Matcher matchTabPattern(String tabName) {
        var m = YEAR_TAB_PATTERN.matcher(tabName);
        if (!m.matches()) {
            throw new IllegalStateException("Tab name does not match year pattern: " + tabName);
        }
        return m;
    }

    /** Parses the year (group 1) from a year-tab name. */
    private static int parseYearFromTabName(String tabName) {
        return Integer.parseInt(matchTabPattern(tabName).group(1));
    }

    private static List<String> splitAliases(String cell) {
        return Arrays.stream(cell.split("[,;]|\\R")).map(String::trim).filter(alias -> hasText(alias)).distinct().toList();
    }

    /** The nickname of the newest imported tab per PSN ID; the tabs are sorted by year. */
    private static Map<String, String> newestNicknames(DriverSheetImportPreview preview, Map<String, String> allParams) {
        var nicknames = new HashMap<String, String>();
        for (var tab : preview.tabPreviews()) {
            if (hasText(allParams.get("seasonId_" + tab.tabName()))) {
                tab.profiles().forEach((psnId, profile) -> {
                    if (hasText(profile.nickname()) && profile.nickname().length() <= MAX_NAME_LENGTH) {
                        nicknames.put(folded(psnId), profile.nickname());
                    }
                });
            }
        }
        return nicknames;
    }

    /** The driver who has the PSN ID or, possibly since an earlier row of this import, the alias; else a new one. */
    private Driver findOrCreate(String psnId, Run run) {
        return driverRepository.findByPsnId(psnId).or(() -> driverMatchingService.findExactDriver(psnId)).orElseGet(() -> {
            var driver = new Driver(psnId, run.nicknames().getOrDefault(folded(psnId), psnId));
            driver.setActive(true);
            var saved = driverRepository.save(driver);
            run.created().add(saved.getId());
            run.result().incrementNewDrivers();
            return saved;
        });
    }

    /**
     * Completes a driver from the sheet row. A nickname that differs from the PSN ID was maintained by hand and
     * stays; an alias that belongs to another driver is reported instead of moved.
     */
    private void applyProfile(Driver driver, String sheetPsnId, TabPreview tab, Run run) {
        boolean existing = !run.created().contains(driver.getId());
        var nickname = run.nicknames().get(folded(sheetPsnId));
        if (nickname != null && driver.getPsnId().equalsIgnoreCase(driver.getNickname()) && !nickname.equals(driver.getNickname())) {
            driver.setNickname(nickname);
            if (existing) {
                run.result().incrementNicknamesAdded();
            }
        }
        if (tab.profile(sheetPsnId).nickname().length() > MAX_NAME_LENGTH) {
            run.result().addProfileNotApplied(sheetPsnId, tab, "the nickname is too long");
        }
        var names = new LinkedHashSet<>(tab.profile(sheetPsnId).aliases());
        names.add(sheetPsnId);
        for (var name : names) {
            boolean known = driver.getPsnId().equalsIgnoreCase(name)
                    || driver.getAliases().stream().anyMatch(alias -> alias.getAlias().equalsIgnoreCase(name));
            if (known) {
                continue;
            }
            var problem = aliasProblem(driver, sheetPsnId, name, tab);
            if (problem.isPresent()) {
                run.result().addProfileNotApplied(sheetPsnId, tab, problem.get());
                continue;
            }
            driver.addAlias(name);
            if (existing) {
                run.result().incrementAliasesAdded();
            }
        }
        driverRepository.save(driver);
    }

    private Optional<String> aliasProblem(Driver driver, String sheetPsnId, String alias, TabPreview tab) {
        if (alias.length() > MAX_NAME_LENGTH) {
            return Optional.of("an alternative PSN ID is too long");
        }
        if (!alias.equalsIgnoreCase(sheetPsnId) && tab.profiles().keySet().stream().anyMatch(alias::equalsIgnoreCase)) {
            return Optional.of("'" + alias + "' has its own row in this tab");
        }
        return driverService.validateAliases(driver.getId(), driver.getPsnId(), List.of(alias)).stream().findFirst();
    }

    private static String folded(String name) {
        return name.toLowerCase(Locale.ROOT);
    }

    /** What all tabs of one import share. */
    private record Run(ExecuteResult result, Map<String, String> nicknames, Set<UUID> created) {}

    /**
     * Safely extracts a cell from a row as a trimmed string.
     * Returns empty string if row is too short or cell is null.
     */
    private String cellToString(List<Object> row, int index) {
        if (row == null || index >= row.size()) {
            return "";
        }
        Object cell = row.get(index);
        return cell == null ? "" : cell.toString().trim();
    }

    /**
     * Resolves a team by shortName with season-aware precedence on multi-match.
     * <p>
     * The {@code teams.short_name} column is intentionally non-unique — a parent team and
     * one of its sub-teams may share the same shortName (e.g. parent {@code ZFS} + sub
     * {@code ZFS}). For seasons with a known REGULAR phase, a candidate that has a
     * {@code PhaseTeam(regularPhase.id, candidate.id)} row wins, allowing the resolver to
     * route to the correct sub-team in GROUPS-layout phases. For legacy seasons without a
     * REGULAR phase (pre-V4), the parent-precedence fallback is preserved.
     * <ol>
     *   <li><b>0 matches:</b> empty — caller emits {@code UNKNOWN_TEAM_CODE}.</li>
     *   <li><b>1 match:</b> return it (parent or solo-sub with its own unique shortName, both legitimate).</li>
     *   <li><b>N matches, regularPhase non-null:</b> return the first candidate with a
     *       {@code PhaseTeam} in that phase. Falls through to parent-precedence if none.</li>
     *   <li><b>N matches, regularPhase null (legacy):</b> return the first {@code parentTeam == null}.</li>
     *   <li><b>N matches, no PhaseTeam, no parent:</b> log WARN, return the first match deterministically.</li>
     * </ol>
     *
     * @param shortName    trimmed team short code from the sheet
     * @param regularPhase the season's REGULAR phase, or {@code null} for legacy seasons without one
     * @return the resolved team, or empty if no team matches
     */
    private Optional<Team> resolveTeamByShortName(String shortName, SeasonPhase regularPhase) {
        List<Team> matches = teamRepository.findAllByShortName(shortName);
        if (matches.isEmpty()) {
            return Optional.empty();
        }
        if (matches.size() == 1) {
            return Optional.of(matches.get(0));
        }
        if (regularPhase != null) {
            Optional<Team> phaseTeamMatch = matches.stream()
                    .filter(t -> phaseTeamRepository
                            .findByPhaseIdAndTeamId(regularPhase.getId(), t.getId())
                            .isPresent())
                    .findFirst();
            if (phaseTeamMatch.isPresent()) {
                return phaseTeamMatch;
            }
        }
        Optional<Team> parent = matches.stream()
                .filter(t -> t.getParentTeam() == null)
                .findFirst();
        if (parent.isPresent()) {
            return parent;
        }
        log.warn("Multiple teams share shortName '{}' with no parent — picking first deterministically (data-integrity issue)", shortName);
        return Optional.of(matches.get(0));
    }

    public record DriverSheetImportPreview(
            List<TabPreview> tabPreviews
    ) {}

    public record TabPreview(
            String tabName,
            int year,
            Integer number,                       // null for legacy ^\d{4}$ tabs
            UUID suggestedSeasonId,
            String ambiguousReason,
            List<NewDriverRow> newDrivers,
            List<NewAssignmentRow> newAssignments,
            List<ConflictRow> conflicts,
            List<FuzzySuggestionRow> fuzzySuggestions,
            List<UnchangedRow> unchanged,
            List<ErrorRow> errors,
            boolean usesGroups,
            Map<String, SheetProfile> profiles    // by the PSN ID of the sheet row
    ) {
        public SheetProfile profile(String psnId) {
            return profiles.getOrDefault(psnId, SheetProfile.EMPTY);
        }
    }

    /** The optional nickname and alternative PSN IDs of a sheet row. */
    public record SheetProfile(String nickname, List<String> aliases) {
        static final SheetProfile EMPTY = new SheetProfile("", List.of());

        public String aliasNames() {
            return String.join(", ", aliases);
        }
    }

    /** Which optional columns the header names. Older tabs hold other values, such as a rating, in the fourth column. */
    private record ProfileColumns(boolean nickname, boolean aliases) {
        static ProfileColumns of(List<List<Object>> rows) {
            var header = rows.isEmpty() ? List.<Object>of() : rows.getFirst();
            return new ProfileColumns(names(header, 1, NICKNAME_HEADER), names(header, 3, ALIAS_HEADER));
        }

        private static boolean names(List<Object> header, int index, Pattern pattern) {
            return header.size() > index && pattern.matcher(String.valueOf(header.get(index))).find();
        }
    }

    public record NewDriverRow(String psnId, String teamShortName) {}

    public record NewAssignmentRow(
            String psnId,
            UUID existingDriverId,
            String teamShortName
    ) {}

    public record ConflictRow(
            String psnId,
            UUID existingDriverId,
            UUID existingSeasonDriverId,
            String existingTeamShortName,
            String sheetTeamShortName
    ) {}

    public record FuzzySuggestionRow(
            String psnId,
            UUID suggestedDriverId,
            String suggestedPsnId,
            String suggestedNickname,
            double similarity,
            String teamShortName,
            String matchedAlias                   // the sheet alias that names the driver, null for a similar spelling
    ) {}

    public record UnchangedRow(
            String psnId,
            UUID existingDriverId,
            UUID existingSeasonDriverId,
            String teamShortName
    ) {}

    public record ErrorRow(
            String psnId,
            String teamCode,
            ErrorReason reason
    ) {}

    public enum ErrorReason {
        BLANK_PSN_ID("PSN ID is blank"),
        BLANK_TEAM_CODE("Team short code is blank"),
        UNKNOWN_TEAM_CODE("Team short code not found"),
        DUPLICATE_IN_TAB("PSN already listed earlier in this tab");

        private final String message;

        ErrorReason(String message) {
            this.message = message;
        }

        public String message() {
            return message;
        }
    }

    @Getter
    public static class ExecuteResult {
        private int newDriversCount;
        private int newAssignmentsCount;
        private int conflictsOverwrittenCount;
        private int conflictsSkippedCount;
        private int unchangedCount;
        private int errorCount;
        private int nicknamesAddedCount;
        private int aliasesAddedCount;
        private final List<String> profilesNotApplied = new ArrayList<>();
        // Holds raw tab names (e.g. "2024" or "2025_S2") so the user-facing flash
        // message can disambiguate multiple seasoned tabs in the same year.
        private final List<String> skippedTabNames = new ArrayList<>();

        /** One line per sheet row whose driver keeps another team in the chosen season or may not be registered for this one. */
        private final List<String> conflictsNotApplied = new ArrayList<>();

        void addConflictNotApplied(String conflict) { conflictsNotApplied.add(conflict); }
        void incrementNewDrivers()           { newDriversCount++; }
        void incrementNewAssignments()       { newAssignmentsCount++; }
        void incrementConflictsOverwritten() { conflictsOverwrittenCount++; }
        void incrementConflictsSkipped()     { conflictsSkippedCount++; }
        void addUnchanged(int n)             { unchangedCount += n; }
        void incrementNicknamesAdded()       { nicknamesAddedCount++; }
        void incrementAliasesAdded()         { aliasesAddedCount++; }
        void addProfileNotApplied(String psnId, TabPreview tab, String why) {
            profilesNotApplied.add("%s (tab %s): %s".formatted(psnId, tab.tabName(), why));
        }
        void addErrors(int n)                { errorCount += n; }
        void addSkippedTab(String tabName)   { skippedTabNames.add(tabName); }

        public boolean hasSkippedTabs() { return !skippedTabNames.isEmpty(); }
    }
}
