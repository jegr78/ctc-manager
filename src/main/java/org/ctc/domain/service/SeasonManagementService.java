package org.ctc.domain.service;

import static org.ctc.util.LogSanitizer.sanitize;

import java.io.IOException;
import java.time.LocalDate;
import java.time.Clock;
import java.time.Instant;
import java.util.*;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.ctc.domain.exception.BusinessRuleException;
import org.ctc.domain.exception.EntityNotFoundException;
import org.ctc.domain.exception.SignupSettingsException;
import org.ctc.domain.model.*;
import org.ctc.domain.repository.*;
import org.ctc.domain.util.HexColor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

@Slf4j
@Service
@RequiredArgsConstructor
public class SeasonManagementService {

    private final SeasonRepository seasonRepository;
    private final PickHistoryReferences pickHistory;
    private final TeamRepository teamRepository;
    private final CarRepository carRepository;
    private final TrackRepository trackRepository;
    private final SeasonTeamRepository seasonTeamRepository;
    private final SeasonTeamPersonRepository seasonTeamPersonRepository;
    private final FileStorageService fileStorageService;
    private final PlayoffRepository playoffRepository;
    private final RaceScoringRepository raceScoringRepository;
    private final MatchScoringRepository matchScoringRepository;
    private final SeasonPhaseService seasonPhaseService;
    private final MatchdayRepository matchdayRepository;
    private final PhaseTeamRepository phaseTeamRepository;
    private final MatchRepository matchRepository;
    private final RaceLineupRepository raceLineupRepository;
    private final PlayoffMatchupRepository playoffMatchupRepository;
    private final PlayoffSeedRepository playoffSeedRepository;
    private final SeasonDriverRepository seasonDriverRepository;
    private final SeasonPhaseRepository seasonPhaseRepository;
    private final InfoGraphicRepository infoGraphicRepository;
    private final TeamSignupRepository teamSignupRepository;
    private final RosterRequestRepository rosterRequestRepository;
    private final TeamPickChannelBindingRepository pickChannelBindingRepository;
    private final ApplicationEventPublisher events;
    private final Clock clock;

    public record SeasonEditFormData(Season season, List<Team> allTeams, List<Car> allCars,
                                     List<Track> allTracks, List<RaceScoring> allRaceScorings,
                                     List<MatchScoring> allMatchScorings) {}

    /** The regular phase's matchdays as Swiss rounds, and their pairings keyed by matchday id. */
    public record SwissRoundData(Season season, List<Matchday> rounds, Map<UUID, List<SwissPairing>> pairings) {}

    /**
     * One Swiss pairing in match orientation. {@code quickScoreRaceId} is the leg that takes a quick
     * score while the pairing is still open, otherwise {@code null}.
     */
    public record SwissPairing(Match match, UUID quickScoreRaceId, Instant dateTime, boolean resultEntryRequired) {}

    @Transactional(readOnly = true)
    public List<Season> findAll() {
        return seasonRepository.findAll();
    }

    @Transactional(readOnly = true)
    public List<Season> findAllNewestFirst() {
        return seasonRepository.findAll().stream().sorted(Season.CHRONOLOGICAL.reversed()).toList();
    }

    @Transactional(readOnly = true)
    public Season findById(UUID id) {
        return seasonRepository.findById(id)
                .orElseThrow(() -> new EntityNotFoundException("Season", id));
    }

    @Transactional(readOnly = true)
    public Optional<Season> findActiveSeason() {
        return seasonRepository.findAll().stream()
                .filter(Season::isActive)
                .findFirst();
    }

    /**
     * Resolves a unique season for the given (year, number) tuple. Wraps
     * {@link SeasonRepository#findByYearAndNumber} (which returns {@link List}
     * because no DB UNIQUE constraint exists) and enforces the contract:
     * <ul>
     *   <li>0 hits → {@link Optional#empty()}</li>
     *   <li>1 hit  → {@link Optional#of(Season)}</li>
     *   <li>&gt;1 hits → {@link BusinessRuleException}</li>
     * </ul>
     */
    public Optional<Season> findUnique(int year, int number) {
        var hits = seasonRepository.findByYearAndNumber(year, number);
        if (hits.size() > 1) {
            throw new BusinessRuleException(
                    "Multiple seasons exist for (" + year + ", " + number
                    + ") — consolidate them first or rename sheet tab to disambiguate");
        }
        return hits.stream().findFirst();
    }

    /**
     * Legacy single-arg overload: resolves a unique season by year alone.
     * Used by the driver-sheet importer when a tab matches the legacy
     * {@code ^\d{4}$} pattern. Same 0/1/many contract as
     * {@link #findUnique(int, int)}.
     */
    public Optional<Season> findUnique(int year) {
        var hits = seasonRepository.findByYear(year);
        if (hits.size() > 1) {
            throw new BusinessRuleException(
                    "Multiple seasons exist for year " + year
                    + " — consolidate them first or rename sheet tab to disambiguate");
        }
        return hits.stream().findFirst();
    }

    @Transactional(readOnly = true)
    public Optional<Season> findByIdOptional(UUID id) {
        return seasonRepository.findById(id);
    }

    @Transactional(readOnly = true)
    public SeasonEditFormData getEditFormData(UUID id) {
        Season season = id != null ? findById(id) : null;
        var allTeams = teamRepository.findAll();
        var allCars = carRepository.findAllByOrderByManufacturerAscNameAsc();
        var allTracks = trackRepository.findAllByOrderByNameAsc();
        var allRaceScorings = raceScoringRepository.findAll();
        var allMatchScorings = matchScoringRepository.findAll();
        return new SeasonEditFormData(season, allTeams, allCars, allTracks, allRaceScorings, allMatchScorings);
    }

    /**
     * Persists a season and, for new seasons, atomically bootstraps a REGULAR
     * {@link SeasonPhase} with LEAGUE layout, sortIndex 0, and null scoring/format/dates.
     * The bootstrap ensures every freshly-created season has a REGULAR phase to attach
     * matchdays to.
     *
     * <p>Phase-owned fields (format, scoring, dates) are NOT updated here — they are
     * managed exclusively via the Phase form (SeasonPhaseController).
     */
    @Transactional
    public Season save(UUID id, String name, int year, int number, String description, boolean active) {
        return saveMetadata(id, name, year, number, description, active, null, null, false, null, null, null, null);
    }

    @Transactional
    public Season save(UUID id, String name, int year, int number, String description, boolean active,
                       String rulebookUrl, String racingEtiquetteUrl) {
        return save(id, name, year, number, description, active, rulebookUrl, racingEtiquetteUrl, null, null, null, null);
    }

    /** A null lineup size, distance unit, selection limit or signup window keeps the stored value, or the default for a new season. */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Season save(UUID id, String name, int year, int number, String description, boolean active,
                       String rulebookUrl, String racingEtiquetteUrl, Integer lineupSize, RaceDistanceUnit distanceUnit, Boolean homeSelectionsOnce,
                       SignupWindow signups) {
        if (lineupSize != null && (lineupSize < 1 || lineupSize > Season.LINEUP_SIZE_MAX)) {
            throw new BusinessRuleException("Drivers per team must be between 1 and " + Season.LINEUP_SIZE_MAX);
        }
        String rulebook;
        String etiquette;
        try {
            rulebook = SeasonDocumentLinks.normalize(rulebookUrl);
            etiquette = SeasonDocumentLinks.normalize(racingEtiquetteUrl);
        } catch (IllegalArgumentException invalid) {
            throw new BusinessRuleException(SeasonDocumentLinks.MESSAGE);
        }
        return saveMetadata(id, name, year, number, description, active, rulebook, etiquette, true, lineupSize, distanceUnit, homeSelectionsOnce, signups);
    }

    private Season saveMetadata(UUID id, String name, int year, int number, String description, boolean active,
                                String rulebookUrl, String racingEtiquetteUrl, boolean updateDocuments, Integer lineupSize, RaceDistanceUnit distanceUnit,
                                Boolean homeSelectionsOnce, SignupWindow signups) {
        if (signups != null && !signups.plausible()) {
            throw new SignupSettingsException("signupClosesAt",
                    "Enter a closing time between " + SignupWindow.FIRST_YEAR + " and " + SignupWindow.LAST_YEAR + ".");
        }
        if (signups != null && signups.accepts(clock.instant())) requireNoOtherOpenSignups(id);
        if (active && seasonRepository.findByActiveTrue().filter(current -> !current.getId().equals(id)).isPresent()) {
            throw new BusinessRuleException("Another season is active. Deactivate it before activating this season.");
        }
        Season season;
        boolean isNew = id == null;
        if (isNew) {
            season = new Season();
        } else {
            season = seasonRepository.findByIdForUpdate(id)
                    .orElseThrow(() -> new EntityNotFoundException("Season", id));
        }
        season.setName(name);
        season.setYear(year);
        season.setNumber(number);
        season.setDescription(description);
        if (updateDocuments) {
            season.setRulebookUrl(rulebookUrl);
            season.setRacingEtiquetteUrl(racingEtiquetteUrl);
        }
        season.setActive(active);
        if (lineupSize != null) season.setLineupSize(lineupSize);
        if (distanceUnit != null) season.setRaceDistanceUnit(distanceUnit);
        if (homeSelectionsOnce != null) season.setHomeSelectionsOnce(homeSelectionsOnce);
        if (signups != null) {
            season.setSignupOpen(signups.open());
            season.setSignupClosesAt(signups.closesAt());
        }
        Season saved;
        try {
            saved = seasonRepository.save(season);
            seasonRepository.flush();
        } catch (org.springframework.dao.DataIntegrityViolationException failure) {
            throw new BusinessRuleException("The season could not be saved. Check that only one season is active and reload before trying again.");
        }

        if (isNew) {
            seasonPhaseService.findByType(saved.getId(), PhaseType.REGULAR)
                    .orElseGet(() -> seasonPhaseService.create(saved.getId(),
                            PhaseType.REGULAR, PhaseLayout.LEAGUE, /*sortIndex*/ 0,
                            /*label*/ null,
                            /*raceScoring*/ null, /*matchScoring*/ null,
                            /*format*/ null,
                            /*startDate*/ null, /*endDate*/ null,
                            /*totalRounds*/ null, /*legs*/ 1, /*eventDurationMinutes*/ null));
            log.info("Auto-bootstrapped REGULAR phase for new season {}", saved.getId());
        }

        log.info("Saved season {} (year={}, number={})", saved.getId(), year, number);
        return saved;
    }

    private void requireNoOtherOpenSignups(UUID id) {
        var openSeasons = seasonRepository.findSignupOpenForUpdate();
        var now = clock.instant();
        openSeasons.stream().filter(other -> !other.getId().equals(id) && other.acceptsSignups(now)).findFirst().ifPresent(other -> {
            throw new SignupSettingsException("signupOpen",
                    "Team signups are open for \"" + other.getDisplayLabel() + "\". Close them there first.");
        });
    }

    @Transactional
    public Season linkRaceResultsThread(UUID seasonId, String threadId) {
        var season = seasonRepository.findById(seasonId)
                .orElseThrow(() -> new EntityNotFoundException("Season", seasonId));
        season.setDiscordRaceResultsThreadId(threadId);
        var saved = seasonRepository.save(season);
        log.info("Linked race-results thread {} to season {}", sanitize(threadId), seasonId);
        return saved;
    }

    @Transactional
    public Season linkStandingsThread(UUID seasonId, String threadId) {
        var season = seasonRepository.findById(seasonId)
                .orElseThrow(() -> new EntityNotFoundException("Season", seasonId));
        season.setDiscordStandingsThreadId(threadId);
        var saved = seasonRepository.save(season);
        log.info("Linked standings thread {} to season {}", sanitize(threadId), seasonId);
        return saved;
    }

    @Transactional
    public Season unlinkRaceResultsThread(UUID seasonId) {
        var season = seasonRepository.findById(seasonId)
                .orElseThrow(() -> new EntityNotFoundException("Season", seasonId));
        season.setDiscordRaceResultsThreadId(null);
        var saved = seasonRepository.save(season);
        log.info("Unlinked race-results thread from season {}", seasonId);
        return saved;
    }

    @Transactional
    public Season unlinkStandingsThread(UUID seasonId) {
        var season = seasonRepository.findById(seasonId)
                .orElseThrow(() -> new EntityNotFoundException("Season", seasonId));
        season.setDiscordStandingsThreadId(null);
        var saved = seasonRepository.save(season);
        log.info("Unlinked standings thread from season {}", seasonId);
        return saved;
    }

    /**
     * Deletes a season with its decided signups and roster requests. Strict pre-check: if the season has open signups,
     * open roster requests or any active phase content (matchdays, playoffs, or {@code phase_teams} rows), the delete is refused with
     * {@link BusinessRuleException} (mapped to HTTP 409 by
     * {@link org.ctc.admin.controller.GlobalExceptionHandler}).
     */
    @Transactional
    public String delete(UUID id) {
        // A signup stored meanwhile must be seen here, or its logo folder would stay.
        var season = seasonRepository.findByIdForUpdate(id).orElseThrow(() -> new EntityNotFoundException("Season", id));
        long open = teamSignupRepository.countBySeasonIdAndStatus(id, SignupStatus.OPEN);
        if (open > 0) {
            throw new BusinessRuleException(open == 1 ? "This season has 1 open team signup. Approve or reject it first."
                    : "This season has " + open + " open team signups. Approve or reject them first.");
        }
        long openRequests = rosterRequestRepository.countBySeasonIdAndStatus(id, RosterRequestStatus.OPEN);
        if (openRequests > 0) {
            throw new BusinessRuleException(openRequests == 1 ? "This season has 1 open roster request. Approve or reject it first."
                    : "This season has " + openRequests + " open roster requests. Approve or reject them first.");
        }
        if (matchdayRepository.existsByPhaseSeasonId(id)
                || playoffRepository.existsByPhaseSeasonId(id)
                || phaseTeamRepository.existsByPhaseSeasonId(id)) {
            throw new BusinessRuleException(
                    "Season has active phases — clear matches/teams before deleting");
        }
        var graphics = infoGraphicRepository.findBySeasonIdOrderBySortIndexAscIdAsc(id);
        infoGraphicRepository.deleteAll(graphics);
        graphics.forEach(graphic -> events.publishEvent(new InfoGraphicDeletedEvent(graphic.getId())));
        teamSignupRepository.deleteAll(teamSignupRepository.findBySeasonId(id));
        seasonRepository.delete(season);
        log.info("Deleted season: {}", season.getName());
        return season.getName();
    }

    @Transactional(readOnly = true)
    public List<RaceScoring> getAllRaceScorings() {
        return raceScoringRepository.findAll();
    }

    @Transactional(readOnly = true)
    public List<MatchScoring> getAllMatchScorings() {
        return matchScoringRepository.findAll();
    }

    @Transactional(readOnly = true)
    public SwissRoundData getSwissRoundData(UUID seasonId) {
        var season = findById(seasonId);
        var rounds = season.getMatchdays().stream()
                .filter(md -> md.getPhase().getPhaseType() == PhaseType.REGULAR)
                .toList();
        Map<UUID, List<SwissPairing>> pairings = new HashMap<>();
        for (var md : rounds) {
            var mdPairings = new ArrayList<SwissPairing>();
            for (var match : md.getMatches()) {
                var legs = match.getRaces();
                var firstLeg = legs.stream().filter(leg -> !leg.hasTeamOverrides()).findFirst()
                        .or(() -> legs.stream().findFirst());
                boolean resultEntryRequired = legs.stream().anyMatch(leg -> !leg.getPenaltyRevisions().isEmpty()
                        || leg.getResults().stream().anyMatch(result -> result.isDisqualified() || !result.getDisqualificationRevisions().isEmpty()));
                boolean open = match.hasTwoTeams() && match.getWalkoverTeam() == null && match.getHomeScore() == null && !resultEntryRequired;
                mdPairings.add(new SwissPairing(match,
                        open ? firstLeg.map(Race::getId).orElse(null) : null,
                        firstLeg.map(Race::getDateTime).orElse(null), resultEntryRequired));
            }
            pairings.put(md.getId(), mdPairings);
        }
        return new SwissRoundData(season, rounds, pairings);
    }

    /**
     * Returns teams available as replacement candidates for a season
     * (all teams not currently active in the season).
     */
    @Transactional(readOnly = true)
    public List<Team> getAvailableTeamsForReplacement(UUID seasonId) {
        var season = seasonRepository.findById(seasonId)
                .orElseThrow(() -> new EntityNotFoundException("Season", seasonId));
        Set<UUID> activeTeamIds = season.getSeasonTeams().stream()
                .filter(st -> !st.isReplaced())
                .map(st -> st.getTeam().getId())
                .collect(Collectors.toSet());
        return teamRepository.findAll().stream()
                .filter(t -> !activeTeamIds.contains(t.getId()))
                .sorted(Comparator.comparing(Team::getShortName))
                .toList();
    }

    /**
     * Adds a team to a season. Auto-adds the parent team when adding a sub-team.
     * Atomically inserts a {@link PhaseTeam} into the REGULAR phase (group=NULL), except for a main team whose sub-teams
     * take part, which is only registered. Refuses a sub-team while its main team holds a place.
     * Returns the team's short name for flash messages.
     */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public String addTeamToSeason(UUID seasonId, UUID teamId) {
        // Locked before the team is read, so that a parent set meanwhile is seen.
        var season = seasonRepository.findByIdForUpdate(seasonId)
                .orElseThrow(() -> new EntityNotFoundException("Season", seasonId));
        var team = teamRepository.findById(teamId)
                .orElseThrow(() -> new EntityNotFoundException("Team", teamId));

        if (!season.containsTeam(team)) {
            boolean onlyRegistered = season.getActiveTeams().stream()
                    .anyMatch(entered -> entered.isSubTeam() && entered.getParentTeam().getId().equals(teamId));
            if (!onlyRegistered) seasonPhaseService.requirePlace(season, team, Set.of());
            addMissingParent(season, team);
            season.addTeam(team);
            seasonRepository.save(season);
            log.info("Added team {} to season {}", sanitize(team.getShortName()), sanitize(season.getName()));

            if (onlyRegistered) return team.getShortName();
            seasonPhaseService.findByType(seasonId, PhaseType.REGULAR).ifPresent(regular -> {
                var existing = phaseTeamRepository.findByPhaseIdAndTeamId(regular.getId(), teamId);
                if (existing.isEmpty()) {
                    phaseTeamRepository.save(new PhaseTeam(regular, team));
                    log.info("Auto-added team {} to REGULAR phase {} (group=NULL)", teamId, regular.getId());
                }
            });
        }

        return team.getShortName();
    }

    private static void addMissingParent(Season season, Team team) {
        if (team.isSubTeam() && !season.containsTeam(team.getParentTeam())) {
            season.addTeam(team.getParentTeam());
            log.info("Auto-added parent team {} to season {}", sanitize(team.getParentTeam().getShortName()), sanitize(season.getName()));
        }
    }

    /**
     * Adds the parent of a team to the seasons of that team and removes the previous parent from those it was only in as
     * a parent. A season in which the team was replaced gets no new parent. A previous parent with people, a rating, a look of its own or a private channel in the season stays.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void followParent(Team team, Team previous) {
        for (var season : seasonRepository.findBySeasonTeamsTeamId(team.getId()).stream().distinct().toList()) {
            if (season.findSeasonTeam(team).filter(SeasonTeam::isReplaced).isEmpty()) addMissingParent(season, team);
            if (previous != null && !hasOwnData(season, previous)) removeUnusedParent(season, previous);
            seasonRepository.save(season);
        }
    }

    private boolean hasOwnData(Season season, Team team) {
        return season.findSeasonTeam(team).filter(entry -> !entry.getPeople().isEmpty() || entry.getRating() != null
                || Stream.of(entry.getPrimaryColor(), entry.getSecondaryColor(), entry.getAccentColor(), entry.getLogoUrl()).anyMatch(Objects::nonNull)).isPresent()
                || pickChannelBindingRepository.existsBySeasonIdAndTeamId(season.getId(), team.getId());
    }

    private void removeUnusedParent(Season season, Team parent) {
        boolean hasOtherSubs = season.getTeams().stream()
                .anyMatch(t -> t.isSubTeam() && t.getParentOrSelf().getId().equals(parent.getId()));
        if (!hasOtherSubs && !phaseTeamRepository.existsByPhaseSeasonIdAndTeamId(season.getId(), parent.getId())
                && !isReferencedInSeason(season, parent)) {
            season.removeTeam(parent);
            log.info("Auto-removed parent team {} from season {} (no sub-teams left)",
                    sanitize(parent.getShortName()), sanitize(season.getName()));
        }
    }

    /** Gives a team of the season its place in the regular phase, without a group, unless it has one. */
    @Transactional
    public void ensureRegularPhasePlace(UUID seasonId, UUID teamId) {
        seasonPhaseService.findByType(seasonId, PhaseType.REGULAR)
                .filter(regular -> phaseTeamRepository.findByPhaseIdAndTeamId(regular.getId(), teamId).isEmpty())
                .ifPresent(regular -> {
                    var team = teamRepository.findById(teamId).orElseThrow(() -> new EntityNotFoundException("Team", teamId));
                    seasonPhaseService.requirePlace(regular.getSeason(), team, Set.of());
                    phaseTeamRepository.save(new PhaseTeam(regular, team));
                    log.info("Added team {} to REGULAR phase {} (group=NULL)", teamId, regular.getId());
                });
    }

    private boolean isReferencedInSeason(Season season, Team team) {
        UUID seasonId = season.getId();
        UUID teamId = team.getId();
        var seasonTeam = season.findSeasonTeam(team);
        boolean inSuccession = seasonTeam.isPresent() && (seasonTeam.get().isReplaced()
                || season.getSeasonTeams().stream().anyMatch(st -> st.getSuccessor() != null
                        && st.getSuccessor().getId().equals(seasonTeam.get().getId())));
        return inSuccession
                || !seasonDriverRepository.findBySeasonIdAndTeamId(seasonId, teamId).isEmpty()
                || matchRepository.existsInSeasonForTeam(seasonId, teamId)
                || raceLineupRepository.existsByRaceMatchdayPhaseSeasonIdAndTeamId(seasonId, teamId)
                || playoffMatchupRepository.existsInSeasonForTeam(seasonId, teamId)
                || playoffSeedRepository.existsByPlayoffPhaseSeasonIdAndTeamId(seasonId, teamId);
    }

    /**
     * Removes a team from a season with sub-team constraint check.
     * Refuses removal while the team itself holds a phase place or is referenced by the season's
     * matches, lineups, drivers, playoff or succession. Auto-removes the parent team once no sub-team
     * remains, unless the parent is still referenced that way.
     */
    @Transactional
    public String removeTeamFromSeason(UUID seasonId, UUID teamId) {
        var season = seasonRepository.findById(seasonId)
                .orElseThrow(() -> new EntityNotFoundException("Season", seasonId));
        var team = teamRepository.findById(teamId)
                .orElseThrow(() -> new EntityNotFoundException("Team", teamId));

        if (phaseTeamRepository.existsByPhaseSeasonIdAndTeamId(seasonId, teamId)) {
            throw new BusinessRuleException(
                    "Cannot remove team from season: team is still assigned to one or more phase rosters. " +
                    "Remove it from all phases first.");
        }
        if (isReferencedInSeason(season, team)) {
            throw new BusinessRuleException("Cannot remove team from season: it has matches, lineups, drivers, "
                    + "playoff places or a team replacement in this season.");
        }

        if (!team.isSubTeam()) {
            boolean hasSubs = season.getTeams().stream()
                    .anyMatch(t -> t.isSubTeam() && t.getParentOrSelf().getId().equals(team.getId()));
            if (hasSubs) {
                throw new IllegalStateException(
                        "Cannot remove parent team " + team.getShortName() + " — remove its sub-teams first");
            }
        }

        season.removeTeamById(teamId);

        if (team.isSubTeam()) {
            removeUnusedParent(season, team.getParentTeam());
        }

        seasonRepository.save(season);
        log.info("Removed team {} from season {}", team.getShortName(), season.getName());

        return team.getShortName();
    }

    /** The people of a season by the ID of their season team; a team without people is missing. */
    @Transactional(readOnly = true)
    public Map<UUID, List<SeasonTeamPerson>> getPeopleBySeasonTeam(UUID seasonId) {
        return seasonTeamPersonRepository.findBySeasonTeamSeasonIdOrderBySortIndexAsc(seasonId).stream()
                .collect(Collectors.groupingBy(person -> person.getSeasonTeam().getId()));
    }

    /**
     * Updates the colors, the people and the optional logo of a season team; its ratings belong to the power rankings.
     * Null instead of a list keeps the people; a list must come with the IDs of the people the owner was shown.
     * Returns the team's short name for flash messages.
     */
    @Transactional(rollbackFor = IOException.class)
    public String updateSeasonTeam(UUID seasonId, UUID seasonTeamId,
                                   String primaryColor, String secondaryColor, String accentColor,
                                   List<PersonInput> people, List<UUID> shownPeople, MultipartFile logoOverride) throws IOException {
        var seasonTeam = seasonTeamForUpdate(seasonTeamId);
        if (!seasonTeam.getSeason().getId().equals(seasonId)) throw new BusinessRuleException("This team belongs to another season.");
        if (people != null) {
            requireShown(seasonTeam, shownPeople);
            replacePeople(seasonTeam, people);
        }
        seasonTeam.setPrimaryColor(HexColor.sanitize(primaryColor));
        seasonTeam.setSecondaryColor(HexColor.sanitize(secondaryColor));
        seasonTeam.setAccentColor(HexColor.sanitize(accentColor));

        if (logoOverride != null && !logoOverride.isEmpty()) {
            String previousUrl = seasonTeam.getLogoUrl();
            String url = fileStorageService.storeImage("season-teams", seasonTeamId, logoOverride);
            fileStorageService.deleteAfterCommit(previousUrl);
            seasonTeam.setLogoUrl(url);
        }

        seasonTeamRepository.save(seasonTeam);
        return seasonTeam.getTeam().getShortName();
    }

    /**
     * Replaces the people of one season team by the list, in its order. An ID keeps that person's entry.
     *
     * @throws BusinessRuleException when a person is invalid or an ID does not belong to this team
     */
    @Transactional
    public void savePeople(UUID seasonTeamId, List<PersonInput> people) {
        replacePeople(seasonTeamForUpdate(seasonTeamId), people);
    }

    private static void requireShown(SeasonTeam seasonTeam, List<UUID> shownPeople) {
        if (seasonTeam.isReplaced()) {
            throw new BusinessRuleException(seasonTeam.getTeam().getShortName() + " was replaced by "
                    + seasonTeam.getActiveSeasonTeam().getTeam().getShortName() + " in this season. Reload the page and edit the people there.");
        }
        var stored = seasonTeam.getPeople().stream().map(SeasonTeamPerson::getId).collect(Collectors.toSet());
        if (!stored.equals(shownPeople == null ? Set.of() : new HashSet<>(shownPeople))) {
            throw new BusinessRuleException("The people of this team changed after the page was opened. Reload the page and try again.");
        }
    }

    private void replacePeople(SeasonTeam seasonTeam, List<PersonInput> people) {
        if (people.size() > SeasonTeam.MAX_PEOPLE) {
            throw new BusinessRuleException("A team can have at most " + SeasonTeam.MAX_PEOPLE + " people.");
        }
        var known = new HashMap<UUID, SeasonTeamPerson>();
        seasonTeam.getPeople().forEach(person -> known.put(person.getId(), person));
        var listed = new ArrayList<SeasonTeamPerson>();
        for (int index = 0; index < people.size(); index++) {
            listed.add(person(seasonTeam, known, people.get(index), index));
        }
        seasonTeam.getPeople().clear();
        seasonTeam.getPeople().addAll(listed);
        log.info("Saved {} people for season team {}", listed.size(), seasonTeam.getId());
    }

    private static SeasonTeamPerson person(SeasonTeam seasonTeam, Map<UUID, SeasonTeamPerson> known, PersonInput input, int index) {
        String field = "people[" + index + "].";
        String who = "person " + (index + 1);
        if (input == null || input.role() == null) throw SignupText.invalid(field + "role", "Choose a role for " + who + ".");
        var person = input.id() == null ? new SeasonTeamPerson(seasonTeam) : known.remove(input.id());
        if (person == null) {
            throw new BusinessRuleException("Person " + (index + 1) + " is no longer in this team's list. Reload the page and try again.");
        }
        person.setSortIndex(index);
        person.setRole(input.role());
        person.setName(SignupText.requiredName(field + "name", "Name of " + who, input.name(), TeamSignupPerson.MAX_NAME));
        person.setDiscordUserId(SignupText.discordUserId(field + "discordUserId", who, input.discordUserId()));
        return person;
    }

    private SeasonTeam seasonTeamForUpdate(UUID seasonTeamId) {
        return seasonTeamRepository.findByIdForUpdate(seasonTeamId)
                .orElseThrow(() -> new EntityNotFoundException("SeasonTeam", seasonTeamId));
    }

    /**
     * Replaces a team in a season with a successor team.
     * The predecessor's results are inherited by the successor in standings, and its people move there.
     * Returns "OLD → NEW" for flash messages.
     */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public String replaceTeam(UUID seasonId, UUID predecessorTeamId, UUID successorTeamId, LocalDate replacedAt) {
        var season = seasonRepository.findByIdForUpdate(seasonId)
                .orElseThrow(() -> new EntityNotFoundException("Season", seasonId));
        var predecessor = teamRepository.findById(predecessorTeamId)
                .orElseThrow(() -> new EntityNotFoundException("Team", predecessorTeamId));
        var successor = teamRepository.findById(successorTeamId)
                .orElseThrow(() -> new EntityNotFoundException("Team", successorTeamId));

        var predecessorSt = season.findSeasonTeam(predecessor)
                .orElseThrow(() -> new IllegalStateException("Team " + predecessor.getShortName() + " not in season"));

        if (predecessorSt.isReplaced()) {
            throw new IllegalStateException("Team " + predecessor.getShortName() + " already replaced");
        }
        if (predecessor.getId().equals(successor.getId())) {
            throw new IllegalStateException("A team cannot replace itself");
        }
        if (season.findSeasonTeam(successor).map(SeasonTeam::isReplaced).orElse(false)) {
            throw new IllegalStateException(successor.getShortName() + " was already replaced and cannot become a successor");
        }
        var inheritedPlaces = new ArrayList<PhaseTeam>();
        for (var phase : seasonPhaseRepository.findBySeasonIdOrderBySortIndex(seasonId)) {
            var place = phaseTeamRepository.findByPhaseIdAndTeamId(phase.getId(), predecessor.getId());
            if (place.isEmpty()) {
                continue;
            }
            if (phaseTeamRepository.findByPhaseIdAndTeamId(phase.getId(), successor.getId()).isPresent()) {
                throw new IllegalStateException(successor.getShortName() + " already holds a place in phase "
                        + (phase.getLabel() != null ? phase.getLabel() : phase.getPhaseType().name()));
            }
            inheritedPlaces.add(place.get());
        }

        if (!inheritedPlaces.isEmpty()) seasonPhaseService.requirePlace(season, successor, Set.of(predecessorTeamId));

        if (!season.containsTeam(successor)) {
            addMissingParent(season, successor);
            season.addTeam(successor);
        }
        seasonRepository.save(season);

        var successorSt = seasonTeamRepository.findBySeasonIdAndTeamId(seasonId, successorTeamId)
                .orElseThrow(() -> new EntityNotFoundException("SeasonTeam", successorTeamId));

        predecessorSt.setSuccessor(successorSt);
        predecessorSt.setReplacedAt(replacedAt);
        // The successor can have the same file name and must not appear with the old logo.
        fileStorageService.deleteAfterCommit("/uploads/" + TeamCardFiles.statsBackground(predecessorSt));
        seasonTeamRepository.save(predecessorSt);
        movePeople(predecessorSt.getId(), successorSt.getId());
        // Standings resolve the predecessor's matches to the successor, so the successor takes each place.
        inheritedPlaces.forEach(place -> place.setTeam(successor));

        log.info("Replaced team {} with {} in season {} (effective {})",
                sanitize(predecessor.getShortName()), sanitize(successor.getShortName()),
                sanitize(season.getName()), replacedAt);

        return predecessor.getShortName() + " → " + successor.getShortName();
    }

    private void movePeople(UUID predecessorId, UUID successorId) {
        // Both rows are locked before their people are read, so that a list saved meanwhile is seen.
        var predecessor = seasonTeamForUpdate(predecessorId);
        var successor = seasonTeamForUpdate(successorId);
        if (predecessor.getPeople().isEmpty()) return;
        var people = SeasonTeamPeople.merged(successor, SeasonTeamPeople.of(predecessor));
        predecessor.getPeople().clear();
        replacePeople(successor, people);
    }

    /**
     * Adds cars to a season's car pool. Returns the number of cars actually added.
     */
    @Transactional
    public int addCarsToSeason(UUID seasonId, List<UUID> carIds) {
        var season = seasonRepository.findByIdForUpdate(seasonId)
                .orElseThrow(() -> new EntityNotFoundException("Season", seasonId));
        requireFixedCarPool(season);
        int added = 0;
        for (UUID carId : carIds) {
            var car = carRepository.findById(carId).orElse(null);
            if (car != null && !season.getCars().contains(car)) {
                season.getCars().add(car);
                added++;
            }
        }
		if (added > 0) {
			seasonRepository.save(season);
		}
        return added;
    }

    /**
     * Removes cars from a season's car pool. Returns the number of car IDs requested for removal.
     */
    @Transactional
    public int removeCarsFromSeason(UUID seasonId, List<UUID> carIds) {
        var season = seasonRepository.findByIdForUpdate(seasonId)
                .orElseThrow(() -> new EntityNotFoundException("Season", seasonId));
        requireFixedCarPool(season);
        pickHistory.requireCarsRetained(seasonId, carIds);
        season.getCars().removeIf(c -> carIds.contains(c.getId()));
        seasonRepository.save(season);
        return carIds.size();
    }

    private static void requireFixedCarPool(Season season) {
        if (season.getCarPoolMode() != CarPoolMode.FIXED_CARS) {
            throw new BusinessRuleException("Car assignment requires fixed car pool mode.");
        }
    }

    /**
     * Adds tracks to a season's track pool. Returns the number of tracks actually added.
     */
    @Transactional
    public int addTracksToSeason(UUID seasonId, List<UUID> trackIds) {
        var season = seasonRepository.findById(seasonId)
                .orElseThrow(() -> new EntityNotFoundException("Season", seasonId));
        int added = 0;
        for (UUID trackId : trackIds) {
            var track = trackRepository.findById(trackId).orElse(null);
            if (track != null && !season.getTracks().contains(track)) {
                season.getTracks().add(track);
                added++;
            }
        }
		if (added > 0) {
			seasonRepository.save(season);
		}
        return added;
    }

    /**
     * Removes tracks from a season's track pool. Returns the number of track IDs requested for removal.
     */
    @Transactional
    public int removeTracksFromSeason(UUID seasonId, List<UUID> trackIds) {
        var season = seasonRepository.findByIdForUpdate(seasonId)
                .orElseThrow(() -> new EntityNotFoundException("Season", seasonId));
        pickHistory.requireTracksRetained(seasonId, trackIds);
        season.getTracks().removeIf(t -> trackIds.contains(t.getId()));
        seasonRepository.save(season);
        return trackIds.size();
    }
}
