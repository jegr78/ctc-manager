package org.ctc.backup.service;

import static org.springframework.util.StringUtils.hasText;

import jakarta.annotation.PostConstruct;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.*;
import lombok.extern.slf4j.Slf4j;
import org.ctc.admin.service.TemplateManageable;
import org.ctc.backup.schema.BackupSchema;
import org.ctc.backup.schema.EntityRef;
import org.ctc.discord.model.DiscordGlobalConfig;
import org.ctc.discord.model.DiscordPost;
import org.ctc.discord.repository.DiscordGlobalConfigRepository;
import org.ctc.discord.repository.DiscordPostRepository;
import org.ctc.domain.model.*;
import org.ctc.domain.service.FileStorageService;
import org.ctc.domain.repository.*;
import org.springframework.beans.BeanUtils;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * DB-read orchestrator for the backup export pipeline.
 *
 * <p>Owns three responsibilities:
 * <ol>
 *   <li>{@link #countRowsPerTable()} — fast row-count probe to populate
 *       {@code manifest.table_counts} BEFORE serializing payload (count first,
 *       serialize second).</li>
 *   <li>{@link #fetchAllForBackup(Class)} — per-entity dispatcher that delegates to
 *       the matching {@code findAllForBackup()} repository method on each repository
 *       enumerated by {@link BackupSchema#getExportOrder()}.</li>
 *   <li>{@link #enumerateReferencedUploads()} — walks Team / SeasonTeam / Car / Track /
 *       RaceAttachment(type=FILE) rows, collects the referenced upload-path URLs,
 *       deduplicates them via {@link LinkedHashSet}, and filters out orphan paths
 *       that do not exist on disk.</li>
 * </ol>
 *
 * <p>Class-level {@code @Transactional(readOnly = true)} is non-negotiable: Hibernate
 * rejects multi-bag fetches ({@code MultipleBagFetchException}), so {@code Season.tracks}
 * cannot be fetched eagerly inside {@code SeasonRepository.findAllForBackup()}. The
 * {@code tracks} collection must therefore materialize lazily inside the still-open
 * Hibernate session that this annotation provides.
 *
 * <p>Architectural note: this service exposes no HTTP-level state; the public methods
 * are pure read-aggregators consumed by {@code BackupArchiveService}.
 */
@Slf4j
@Service
@Transactional(readOnly = true)
public class BackupExportService {

	private final BackupSchema backupSchema;

	private final CarRepository carRepository;
	private final TrackRepository trackRepository;
	private final RaceScoringRepository raceScoringRepository;
	private final MatchScoringRepository matchScoringRepository;
	private final DriverRepository driverRepository;
	private final PsnAliasRepository psnAliasRepository;
	private final TeamRepository teamRepository;
	private final SeasonRepository seasonRepository;
	private final SeasonPhaseRepository seasonPhaseRepository;
	private final SeasonPhaseGroupRepository seasonPhaseGroupRepository;
	private final PhaseTeamRepository phaseTeamRepository;
	private final SeasonTeamRepository seasonTeamRepository;
	private final SeasonDriverRepository seasonDriverRepository;
	private final PlayoffRepository playoffRepository;
	private final PlayoffRoundRepository playoffRoundRepository;
	private final PlayoffMatchupRepository playoffMatchupRepository;
	private final PlayoffSeedRepository playoffSeedRepository;
	private final MatchdayRepository matchdayRepository;
	private final MatchRepository matchRepository;
	private final RaceRepository raceRepository;
	private final RaceLineupRepository raceLineupRepository;
	private final RaceResultRepository raceResultRepository;
	private final RaceSettingsRepository raceSettingsRepository;
	private final RaceAttachmentRepository raceAttachmentRepository;
	private final DiscordGlobalConfigRepository discordGlobalConfigRepository;
	private final DiscordPostRepository discordPostRepository;
	private final SiteSlugRepository siteSlugRepository;
    private final SeasonCarPoolEntryRepository poolEntries;
    private final SeasonCarPoolClauseRepository poolClauses;
    private final SeasonCarPoolMemberRepository poolMembers;
    private final MatchdayPickRepository picks;
    private final MatchdayPickRevisionRepository pickRevisions;
    private final MatchdayPickDecisionRepository pickDecisions;
    private final TeamPickChannelBindingRepository pickBindings;
    private final LineupSubmissionRepository lineupSubmissions;
    private final LineupSubmissionRevisionRepository lineupRevisions;
    private final LineupWindowEventRepository lineupWindows;
    private final CarImageRepository carImages;
    private final FileStorageService files;
    private final TrackImageRepository trackImages;
    private final org.ctc.domain.repository.MusicTrackRepository musicTracks;
    private final org.ctc.domain.repository.InfoGraphicRepository infoGraphics;
    private final org.ctc.domain.repository.PowerRankingRepository powerRankings;
    private final org.ctc.domain.repository.RecordedIncidentRepository recordedIncidents;
    private final org.ctc.domain.repository.CommunityLinkRepository communityLinks;
    private final org.ctc.domain.repository.RosterRequestRepository rosterRequests;
    private final TeamSignupRepository teamSignups;
    private final TeamSignupPersonRepository teamSignupPeople;
    private final SeasonTeamPersonRepository seasonTeamPeople;
    private final PickPublicationAttemptRepository publicationAttempts;
    private final PickPublicationSnapshotRepository publicationSnapshots;
    private final IncidentMatchContextRepository incidentContexts;
    private final IncidentReportWindowRepository incidentWindows;
    private final IncidentReportRepository incidentReports;
    private final IncidentReportRevisionRepository incidentRevisions;
    private final IncidentReportEventRepository incidentEvents;
    private final IncidentDeliveryRepository incidentDeliveries;
    private final IncidentThreadPublicationRepository incidentThreads;
    private final IncidentRulingRepository incidentRulings;
    private final IncidentRulingRevisionRepository rulingRevisions;
    private final IncidentRulingPublicationRepository rulingPublications;
    private final RacePenaltyRevisionRepository penaltyRevisions;
    private final RaceDisqualificationRevisionRepository disqualificationRevisions;


	private final String uploadDirRaw;

	private Map<Class<?>, JpaRepository<?, ?>> repositoriesByEntityClass;
	private final ObjectProvider<TemplateManageable> graphicTemplates;
	private Path uploadRoot;

	public BackupExportService(
			BackupSchema backupSchema,
			CarRepository carRepository,
			TrackRepository trackRepository,
			RaceScoringRepository raceScoringRepository,
			MatchScoringRepository matchScoringRepository,
			DriverRepository driverRepository,
			PsnAliasRepository psnAliasRepository,
			TeamRepository teamRepository,
			SeasonRepository seasonRepository,
			SeasonPhaseRepository seasonPhaseRepository,
			SeasonPhaseGroupRepository seasonPhaseGroupRepository,
			PhaseTeamRepository phaseTeamRepository,
			SeasonTeamRepository seasonTeamRepository,
			SeasonDriverRepository seasonDriverRepository,
			PlayoffRepository playoffRepository,
			PlayoffRoundRepository playoffRoundRepository,
			PlayoffMatchupRepository playoffMatchupRepository,
			PlayoffSeedRepository playoffSeedRepository,
			MatchdayRepository matchdayRepository,
			MatchRepository matchRepository,
			RaceRepository raceRepository,
			RaceLineupRepository raceLineupRepository,
			RaceResultRepository raceResultRepository,
			RaceSettingsRepository raceSettingsRepository,
			RaceAttachmentRepository raceAttachmentRepository,
			DiscordGlobalConfigRepository discordGlobalConfigRepository,
			DiscordPostRepository discordPostRepository,
			SiteSlugRepository siteSlugRepository,
            SeasonCarPoolEntryRepository poolEntries,
            SeasonCarPoolClauseRepository poolClauses,
            SeasonCarPoolMemberRepository poolMembers,
            MatchdayPickRepository picks,
            MatchdayPickRevisionRepository pickRevisions,
            MatchdayPickDecisionRepository pickDecisions,
            TeamPickChannelBindingRepository pickBindings,
            PickPublicationAttemptRepository publicationAttempts,
            PickPublicationSnapshotRepository publicationSnapshots,
            IncidentMatchContextRepository incidentContexts,
            IncidentReportWindowRepository incidentWindows,
            IncidentReportRepository incidentReports,
            IncidentReportRevisionRepository incidentRevisions,
            IncidentReportEventRepository incidentEvents,
            IncidentDeliveryRepository incidentDeliveries,
            IncidentThreadPublicationRepository incidentThreads,
            IncidentRulingRepository incidentRulings, IncidentRulingRevisionRepository rulingRevisions, IncidentRulingPublicationRepository rulingPublications,
            RacePenaltyRevisionRepository penaltyRevisions,
            RaceDisqualificationRevisionRepository disqualificationRevisions,
            LineupSubmissionRepository lineupSubmissions,
            LineupSubmissionRevisionRepository lineupRevisions,
            LineupWindowEventRepository lineupWindows,
            CarImageRepository carImages,
            TrackImageRepository trackImages,
            org.ctc.domain.repository.MusicTrackRepository musicTracks,
            org.ctc.domain.repository.InfoGraphicRepository infoGraphics,
            org.ctc.domain.repository.PowerRankingRepository powerRankings,
            org.ctc.domain.repository.RecordedIncidentRepository recordedIncidents,
            org.ctc.domain.repository.CommunityLinkRepository communityLinks,
            org.ctc.domain.repository.RosterRequestRepository rosterRequests,
            TeamSignupRepository teamSignups,
            TeamSignupPersonRepository teamSignupPeople,
            SeasonTeamPersonRepository seasonTeamPeople,
            FileStorageService files,
			ObjectProvider<TemplateManageable> graphicTemplates,
			@Value("${app.upload-dir:data/dev/uploads}") String uploadDirRaw
	) {
		this.backupSchema = backupSchema;
		this.graphicTemplates = graphicTemplates;
		this.carRepository = carRepository;
		this.trackRepository = trackRepository;
		this.raceScoringRepository = raceScoringRepository;
		this.matchScoringRepository = matchScoringRepository;
		this.driverRepository = driverRepository;
		this.psnAliasRepository = psnAliasRepository;
		this.teamRepository = teamRepository;
		this.seasonRepository = seasonRepository;
		this.seasonPhaseRepository = seasonPhaseRepository;
		this.seasonPhaseGroupRepository = seasonPhaseGroupRepository;
		this.phaseTeamRepository = phaseTeamRepository;
		this.seasonTeamRepository = seasonTeamRepository;
		this.seasonDriverRepository = seasonDriverRepository;
		this.playoffRepository = playoffRepository;
		this.playoffRoundRepository = playoffRoundRepository;
		this.playoffMatchupRepository = playoffMatchupRepository;
		this.playoffSeedRepository = playoffSeedRepository;
		this.matchdayRepository = matchdayRepository;
		this.matchRepository = matchRepository;
		this.raceRepository = raceRepository;
		this.raceLineupRepository = raceLineupRepository;
		this.raceResultRepository = raceResultRepository;
		this.raceSettingsRepository = raceSettingsRepository;
		this.raceAttachmentRepository = raceAttachmentRepository;
		this.discordGlobalConfigRepository = discordGlobalConfigRepository;
		this.discordPostRepository = discordPostRepository;
		this.siteSlugRepository = siteSlugRepository;
        this.poolEntries = poolEntries;
        this.poolClauses = poolClauses;
        this.poolMembers = poolMembers;
        this.picks = picks;
        this.pickRevisions = pickRevisions;
        this.pickDecisions = pickDecisions;
        this.pickBindings = pickBindings;
        this.lineupSubmissions = lineupSubmissions;
        this.lineupRevisions = lineupRevisions;
        this.lineupWindows = lineupWindows;
        this.carImages = carImages;
        this.trackImages = trackImages;
        this.musicTracks = musicTracks;
        this.infoGraphics = infoGraphics;
        this.powerRankings = powerRankings;
        this.recordedIncidents = recordedIncidents;
        this.communityLinks = communityLinks;
        this.rosterRequests = rosterRequests;
        this.teamSignups = teamSignups;
        this.teamSignupPeople = teamSignupPeople;
        this.seasonTeamPeople = seasonTeamPeople;
        this.publicationAttempts = publicationAttempts;
        this.publicationSnapshots = publicationSnapshots;
        this.incidentContexts = incidentContexts;
        this.incidentWindows = incidentWindows;
        this.incidentReports = incidentReports;
        this.incidentRevisions = incidentRevisions;
        this.incidentEvents = incidentEvents;
        this.incidentDeliveries = incidentDeliveries;
        this.incidentThreads = incidentThreads;
        this.incidentRulings = incidentRulings; this.rulingRevisions = rulingRevisions; this.rulingPublications = rulingPublications;
        this.penaltyRevisions = penaltyRevisions;
        this.disqualificationRevisions = disqualificationRevisions;
		this.files = files;
		this.uploadDirRaw = uploadDirRaw;
	}

	@PostConstruct
	void initialize() {
		this.uploadRoot = Paths.get(uploadDirRaw).toAbsolutePath().normalize();
		this.repositoriesByEntityClass = new HashMap<>();
		this.repositoriesByEntityClass.put(Car.class, carRepository);
		this.repositoriesByEntityClass.put(Track.class, trackRepository);
		this.repositoriesByEntityClass.put(RaceScoring.class, raceScoringRepository);
		this.repositoriesByEntityClass.put(MatchScoring.class, matchScoringRepository);
		this.repositoriesByEntityClass.put(Driver.class, driverRepository);
		this.repositoriesByEntityClass.put(PsnAlias.class, psnAliasRepository);
		this.repositoriesByEntityClass.put(Team.class, teamRepository);
		this.repositoriesByEntityClass.put(Season.class, seasonRepository);
		this.repositoriesByEntityClass.put(SeasonPhase.class, seasonPhaseRepository);
		this.repositoriesByEntityClass.put(SeasonPhaseGroup.class, seasonPhaseGroupRepository);
		this.repositoriesByEntityClass.put(PhaseTeam.class, phaseTeamRepository);
		this.repositoriesByEntityClass.put(SeasonTeam.class, seasonTeamRepository);
		this.repositoriesByEntityClass.put(SeasonDriver.class, seasonDriverRepository);
		this.repositoriesByEntityClass.put(Playoff.class, playoffRepository);
		this.repositoriesByEntityClass.put(PlayoffRound.class, playoffRoundRepository);
		this.repositoriesByEntityClass.put(PlayoffMatchup.class, playoffMatchupRepository);
		this.repositoriesByEntityClass.put(PlayoffSeed.class, playoffSeedRepository);
		this.repositoriesByEntityClass.put(Matchday.class, matchdayRepository);
		this.repositoriesByEntityClass.put(Match.class, matchRepository);
		this.repositoriesByEntityClass.put(Race.class, raceRepository);
        this.repositoriesByEntityClass.put(RacePenaltyRevision.class, penaltyRevisions);
        this.repositoriesByEntityClass.put(RaceDisqualificationRevision.class, disqualificationRevisions);
		this.repositoriesByEntityClass.put(RaceLineup.class, raceLineupRepository);
		this.repositoriesByEntityClass.put(RaceResult.class, raceResultRepository);
		this.repositoriesByEntityClass.put(RaceSettings.class, raceSettingsRepository);
		this.repositoriesByEntityClass.put(RaceAttachment.class, raceAttachmentRepository);
		this.repositoriesByEntityClass.put(DiscordGlobalConfig.class, discordGlobalConfigRepository);
		this.repositoriesByEntityClass.put(DiscordPost.class, discordPostRepository);
		this.repositoriesByEntityClass.put(SiteSlug.class, siteSlugRepository);
        this.repositoriesByEntityClass.put(SeasonCarPoolEntry.class, poolEntries);
        this.repositoriesByEntityClass.put(SeasonCarPoolClause.class, poolClauses);
        this.repositoriesByEntityClass.put(SeasonCarPoolMember.class, poolMembers);
        this.repositoriesByEntityClass.put(MatchdayPick.class, picks);
        this.repositoriesByEntityClass.put(MatchdayPickRevision.class, pickRevisions);
        this.repositoriesByEntityClass.put(MatchdayPickDecision.class, pickDecisions);
        this.repositoriesByEntityClass.put(TeamPickChannelBinding.class, pickBindings);
        this.repositoriesByEntityClass.put(LineupSubmission.class, lineupSubmissions);
        this.repositoriesByEntityClass.put(LineupSubmissionRevision.class, lineupRevisions);
        this.repositoriesByEntityClass.put(LineupWindowEvent.class, lineupWindows);
        this.repositoriesByEntityClass.put(CarImage.class, carImages);
        this.repositoriesByEntityClass.put(TrackImage.class, trackImages);
        this.repositoriesByEntityClass.put(org.ctc.domain.model.MusicTrack.class, musicTracks);
        this.repositoriesByEntityClass.put(org.ctc.domain.model.InfoGraphic.class, infoGraphics);
        this.repositoriesByEntityClass.put(org.ctc.domain.model.PowerRanking.class, powerRankings);
        this.repositoriesByEntityClass.put(org.ctc.domain.model.RecordedIncident.class, recordedIncidents);
        this.repositoriesByEntityClass.put(org.ctc.domain.model.CommunityLink.class, communityLinks);
        this.repositoriesByEntityClass.put(org.ctc.domain.model.RosterRequest.class, rosterRequests);
        this.repositoriesByEntityClass.put(TeamSignup.class, teamSignups);
        this.repositoriesByEntityClass.put(TeamSignupPerson.class, teamSignupPeople);
        this.repositoriesByEntityClass.put(SeasonTeamPerson.class, seasonTeamPeople);
        this.repositoriesByEntityClass.put(PickPublicationAttempt.class, publicationAttempts);
        this.repositoriesByEntityClass.put(PickPublicationSnapshot.class, publicationSnapshots);
        this.repositoriesByEntityClass.put(IncidentMatchContext.class, incidentContexts);
        this.repositoriesByEntityClass.put(IncidentReportWindow.class, incidentWindows);
        this.repositoriesByEntityClass.put(IncidentReport.class, incidentReports);
        this.repositoriesByEntityClass.put(IncidentReportRevision.class, incidentRevisions);
        this.repositoriesByEntityClass.put(IncidentReportEvent.class, incidentEvents);
        this.repositoriesByEntityClass.put(IncidentDelivery.class, incidentDeliveries);
        this.repositoriesByEntityClass.put(IncidentThreadPublication.class, incidentThreads);
        this.repositoriesByEntityClass.put(IncidentRuling.class, incidentRulings);
        this.repositoriesByEntityClass.put(IncidentRulingRevision.class, rulingRevisions);
        this.repositoriesByEntityClass.put(IncidentRulingPublication.class, rulingPublications);
		log.info("BackupExportService initialized: uploadRoot={}, repositoryCount={}",
				uploadRoot, repositoriesByEntityClass.size());
	}

	/**
	 * Returns the row count for each entity in {@link BackupSchema#getExportOrder()} order,
	 * keyed by {@link EntityRef#tableName()}. The returned {@link LinkedHashMap} preserves
	 * the export ordering so that downstream consumers (the manifest's {@code tableCounts}
	 * field) emit deterministic JSON regardless of map-iteration semantics.
	 */
	public Map<String, Long> countRowsPerTable() {
		Map<String, Long> counts = new LinkedHashMap<>();
		for (EntityRef ref : backupSchema.getExportOrder()) {
			JpaRepository<?, ?> repo = lookupRepository(ref.entityClass());
			counts.put(ref.tableName(), repo.count());
		}
		log.debug("countRowsPerTable computed {} entries", counts.size());
		return counts;
	}

	/**
	 * Dispatches to the right repository's {@code findAllForBackup()} method for the
	 * given entity class. Throws {@link IllegalArgumentException} if no repository is
	 * registered for the class (should never happen in production because
	 * {@link BackupSchema#getExportOrder()} is the contract) or {@link IllegalStateException}
	 * if the registered repository does not declare {@code findAllForBackup()}.
	 */
	public List<?> fetchAllForBackup(Class<?> entityClass) {
		JpaRepository<?, ?> repo = lookupRepository(entityClass);
		try {
			Method method = repo.getClass().getMethod("findAllForBackup");
			List<?> result = (List<?>) method.invoke(repo);
			return isGallery(entityClass) ? withStoredFile(result) : result;
		} catch (NoSuchMethodException ex) {
			throw new IllegalStateException(
					"Repository for " + entityClass.getSimpleName()
							+ " does not declare findAllForBackup() — backup-export contract violation", ex);
		} catch (ReflectiveOperationException ex) {
			Throwable cause = ex.getCause() != null ? ex.getCause() : ex;
			String context = "Reflective invocation of findAllForBackup() on "
					+ entityClass.getSimpleName() + " failed";
			if (cause instanceof RuntimeException re) {
				throw new IllegalStateException(context, re);
			}
			throw new RuntimeException(context, cause);
		}
	}

	/**
	 * Enumerates every upload-file reference held by the database, deduplicates them,
	 * and filters out orphan references whose target file does not exist on disk.
	 *
	 * <p>Order of traversal: {@code Team.logoUrl} → {@code SeasonTeam.logoUrl} →
	 * {@code Car.imageUrl} → {@code Track.imageUrl} → {@code RaceAttachment.url}
	 * (only entries with {@code type=FILE} — {@code LINK} attachments hold absolute
	 * URLs that have nothing to do with the local upload directory), then the custom graphic
	 * templates, which no table references.
	 *
	 * <p>Returns an immutable-in-spirit, insertion-ordered list of {@link UploadEntry}
	 * records. Each record carries both the absolute filesystem path (for the writer)
	 * and the relative path (for the ZIP entry name).
	 */
	public List<UploadEntry> enumerateReferencedUploads() {
		Set<String> relativePaths = new LinkedHashSet<>();

		teamRepository.findAll().forEach(team ->
				addIfPresent(relativePaths, team.getLogoUrl()));
		seasonTeamRepository.findAll().forEach(seasonTeam ->
				addIfPresent(relativePaths, seasonTeam.getLogoUrl()));
		carRepository.findAll().forEach(car ->
				addIfPresent(relativePaths, car.getImageUrl()));
		trackRepository.findAll().forEach(track ->
				addIfPresent(relativePaths, track.getImageUrl()));
		raceAttachmentRepository.findAll().forEach(attachment -> {
			if (attachment.getType() == AttachmentType.FILE) {
				addIfPresent(relativePaths, attachment.getUrl());
			}
		});

		List<UploadEntry> entries = new ArrayList<>();
		int orphans = 0;
		for (String relative : relativePaths) {
			Path absolute = uploadRoot.resolve(relative).toAbsolutePath().normalize();
			// Defense-in-depth: the resolved path MUST stay within uploadRoot.
			// A malicious DB value such as "../../../../etc/passwd" would normalize
			// to a path OUTSIDE uploadRoot — reject before any Files.exists() probe
			// so we don't leak filesystem-state via timing.
			if (!absolute.startsWith(uploadRoot)) {
				log.warn("Skipping path-traversal upload reference: {} (resolved to {} outside {})",
						sanitizeForLog(relative), absolute, uploadRoot);
				continue;
			}
			if (!Files.exists(absolute)) {
				log.warn("Skipping orphan upload reference: {} (resolved to {})",
						sanitizeForLog(relative), absolute);
				orphans++;
				continue;
			}
			entries.add(new UploadEntry(absolute, relative));
		}
		graphicTemplates.orderedStream().map(TemplateManageable::customTemplateFile)
				.map(file -> new UploadEntry(uploadRoot.resolve(file), file))
				.filter(template -> Files.exists(template.absolutePath()))
				.forEach(entries::add);
		log.debug("enumerateReferencedUploads found {} unique on-disk uploads (skipped {} orphans)",
				entries.size(), orphans);
		return entries;
	}

	/**
	 * Strips the {@code /uploads/} prefix (if present) and adds the relative remainder
	 * to {@code set}. Blank or null URLs and URLs that do not point at the local upload
	 * mount are ignored. Defense-in-depth against URL strings whose {@code "/uploads/"}
	 * convention has drifted (e.g. an entity carrying an external CDN reference).
	 */
	private static void addIfPresent(Set<String> set, String url) {
		if (!hasText(url)) {
			return;
		}
		String prefix = "/uploads/";
		if (!url.startsWith(prefix)) {
			return;
		}
		String relative = url.substring(prefix.length());
		if (!hasText(relative)) {
			return;
		}
		set.add(relative);
	}

	/** Tables whose rows and files the archive writer takes from one snapshot. */
	public static boolean isGallery(Class<?> entityClass) {
		return entityClass == CarImage.class || entityClass == TrackImage.class || entityClass == org.ctc.domain.model.MusicTrack.class
				|| entityClass == TeamSignup.class;
	}

	/** The upload files of exactly these snapshot rows. */
	public List<UploadEntry> galleryUploads(List<?> images) {
		return images.stream().map(row -> ((org.ctc.domain.model.StoredFileRow) row).storedFilePath()).filter(Objects::nonNull).map(path -> {
			String relative = path.substring("/uploads/".length());
			return new UploadEntry(uploadRoot.resolve(relative).toAbsolutePath().normalize(), relative);
		}).toList();
	}

	/**
	 * Gallery rows whose file is gone cannot be restored, so the export leaves them out; a signup only loses its logo.
	 * The data audit lists both.
	 */
	private List<?> withStoredFile(List<?> images) {
		var kept = new ArrayList<Object>();
		for (Object row : images) {
			if (row instanceof TeamSignup signup) {
				kept.add(withStoredLogo(signup));
				continue;
			}
			var image = (org.ctc.domain.model.StoredFileRow) row;
			if (files.exists(image.storedFilePath())) {
				kept.add(row);
			} else {
				log.warn("Leaving row {} out of the backup because its file {} is missing; see the data audit",
						image.getId(), sanitizeForLog(image.storedFilePath()));
			}
		}
		return kept;
	}

	private TeamSignup withStoredLogo(TeamSignup signup) {
		if (signup.getLogoUrl() == null
				|| TeamSignup.isOwnLogo(signup.getId(), signup.getLogoUrl()) && files.exists(signup.getLogoUrl())) return signup;
		log.warn("Exporting team signup {} without its logo, which is missing or outside its folder; see the data audit", signup.getId());
		var copy = new TeamSignup();
		BeanUtils.copyProperties(signup, copy, "people");
		copy.setLogoUrl(null);
		return copy;
	}

	private static String sanitizeForLog(String value) {
		if (value == null) {
			return null;
		}
		return value.replace('\r', '_').replace('\n', '_');
	}

	private JpaRepository<?, ?> lookupRepository(Class<?> entityClass) {
		JpaRepository<?, ?> repo = repositoriesByEntityClass.get(entityClass);
		if (repo == null) {
			List<String> registered = repositoriesByEntityClass.keySet().stream()
					.map(Class::getSimpleName)
					.sorted()
					.toList();
			throw new IllegalArgumentException(
					"No repository registered for entity class " + entityClass.getName()
							+ " — must be one of the " + repositoriesByEntityClass.size()
							+ " BackupSchema.getExportOrder() entities. Registered entities: "
							+ registered);
		}
		return repo;
	}
}
