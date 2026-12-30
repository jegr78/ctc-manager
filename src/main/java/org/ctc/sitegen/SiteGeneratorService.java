package org.ctc.sitegen;

import java.io.IOException;
import java.io.InputStream;
import java.nio.channels.FileChannel;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.locks.ReentrantLock;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.ctc.domain.model.Season;
import org.ctc.domain.model.Team;
import org.ctc.domain.repository.PlayoffRepository;
import org.ctc.domain.repository.SeasonDriverRepository;
import org.ctc.domain.repository.SeasonRepository;
import org.ctc.domain.repository.SeasonTeamRepository;
import org.ctc.domain.service.CommunityLinkService;
import org.ctc.domain.service.DriverRankingService;
import org.ctc.domain.service.DriverStatsService;
import org.ctc.domain.service.PngConverter;
import org.ctc.domain.service.SeasonPhaseService;
import org.ctc.domain.service.StandingsService;
import org.ctc.domain.service.TeamStatsService;
import org.ctc.domain.stats.DriverStats;
import org.ctc.domain.stats.StatsPeriod;
import org.ctc.domain.stats.TeamStats;
import org.ctc.sitegen.model.NextEventView;
import org.ctc.sitegen.model.SiteLink;
import org.ctc.sitegen.model.TeamLook;
import org.ctc.sitegen.model.TeamLooks;
import org.ctc.sitegen.publication.SitePublicationService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.thymeleaf.context.Context;

@Slf4j
@Service
@RequiredArgsConstructor
@EnableConfigurationProperties(SiteProperties.class)
public class SiteGeneratorService {

    private final SeasonRepository seasonRepository;
    private final SeasonDriverRepository seasonDriverRepository;
    private final StandingsService standingsService;
    private final TeamStatsService teamStatsService;
    private final DriverRankingService driverRankingService;
    private final DriverStatsService driverStatsService;
    private final PlayoffPageGenerator playoffPageGenerator;
    private final PlayoffRepository playoffRepository;
    private final SeasonTeamRepository seasonTeamRepository;
    private final SiteProperties siteProperties;
    private final YouTubeScraperService youTubeScraperService;
    private final SeasonPhaseService seasonPhaseService;
    private final TemplateWriter templateWriter;
    private final StandingsPageGenerator standingsPageGenerator;
    private final DriverRankingPageGenerator driverRankingPageGenerator;
    private final MatchdaysPageGenerator matchdaysPageGenerator;
    private final TeamProfilePageGenerator teamProfilePageGenerator;
    private final DriverProfilePageGenerator driverProfilePageGenerator;
    private final CareerProfilePageGenerator careerProfilePageGenerator;
    private final SitePublicationService publicationService;
    private final IncidentPageGenerator incidentPageGenerator;
    private final InfoPageGenerator infoPageGenerator;
    private final CalendarPageGenerator calendarPageGenerator;
    private final SignupPageGenerator signupPageGenerator;
    private final StatisticsPageGenerator statisticsPageGenerator;
    private final PngConverter pngConverter;
    private final CommunityLinkService communityLinks;
    private static final String STAGING_INFIX = ".generating-";

    private final ReentrantLock generationLock = new ReentrantLock();

    @Value("${app.upload-dir:data/dev/uploads}")
    private String uploadDir;

    public void setOutputDir(String outputDir) {
        siteProperties.setOutputDir(outputDir);
    }

    public void setUploadDir(String uploadDir) {
        this.uploadDir = uploadDir;
    }

    /**
     * Generates the whole site into a staging directory next to the output directory and
     * replaces the output only when generation and validation succeeded; a failure leaves the
     * previous site in place. A generation that starts while another one runs, in this or another
     * process, is rejected.
     */
    @Transactional(readOnly = true)
    public GenerationResult generate() {
        if (!generationLock.tryLock()) {
            return busy();
        }
        try {
            Path target = resolveTarget();
            Files.createDirectories(Objects.requireNonNull(target.getParent(), "output directory has no parent"));
            Path lockFile = target.resolveSibling(target.getFileName() + ".lock");
            try (var channel = FileChannel.open(lockFile, StandardOpenOption.CREATE, StandardOpenOption.WRITE);
                 var processLock = channel.tryLock()) {
                return processLock == null ? busy() : generateAndPublish(target);
            } catch (OverlappingFileLockException e) {
                return busy();
            }
        } catch (IOException | IllegalArgumentException e) {
            log.error("Site generation could not start", e);
            var result = new GenerationResult();
            result.addError("Generation failed: " + e.getMessage());
            return result;
        } finally {
            generationLock.unlock();
        }
    }

    private static GenerationResult busy() {
        var result = new GenerationResult();
        result.addError("A site generation is already running. Try again when it has finished.");
        return result;
    }

    private Path resolveTarget() {
        Path target = Path.of(siteProperties.getOutputDir()).toAbsolutePath().normalize();
        if (target.getNameCount() < 2) {
            throw new IllegalArgumentException("Refusing to publish to dangerously short path: " + target);
        }
        var protectedDirs = new java.util.ArrayList<>(List.of(Path.of("").toAbsolutePath().normalize()));
        if (uploadDir != null) {
            protectedDirs.add(Path.of(uploadDir).toAbsolutePath().normalize());
        }
        for (Path protectedDir : protectedDirs) {
            if (protectedDir.startsWith(target)) {
                throw new IllegalArgumentException(
                        "Refusing to publish to " + target + ", which contains " + protectedDir);
            }
        }
        return target;
    }

    private GenerationResult generateAndPublish(Path target) {
        var result = new GenerationResult();
        Path staging = null;
        try {
            removeStaleStaging(target);
            restorePrevious(target);
            staging = Files.createDirectory(target.resolveSibling(target.getFileName() + STAGING_INFIX + UUID.randomUUID()));
            generateInto(staging, result);
            if (!result.hasErrors()) {
                validate(staging);
                var snapshot = publicationService.capture(staging);
                publish(staging, target);
                result.snapshot = snapshot;
                log.info("Site generation complete: {} pages", result.getPagesGenerated());
            }
        } catch (IOException | RuntimeException e) {
            log.error("Site generation failed; the previous site stays published", e);
            result.addError("Generation failed: " + e.getMessage());
        } finally {
            if (staging != null) {
                try {
                    deleteTree(staging);
                } catch (IOException e) {
                    log.warn("Could not remove the staging directory {}", staging, e);
                }
            }
        }
        return result;
    }

    private void generateInto(Path outPath, GenerationResult result) throws IOException {
        var allSeasons = seasonRepository.findAll();
        var productionSeasons = allSeasons.stream()
                .filter(s -> siteProperties.isIncludeTestSeasons() || !s.getName().contains("Test"))
                .toList();
        // The navigation may only point at a season whose pages this run generates.
        var activeSeason = seasonRepository.findByActiveTrue()
                .filter(productionSeasons::contains)
                .filter(s -> seasonPhaseService.findByType(s.getId(), org.ctc.domain.model.PhaseType.REGULAR).isPresent())
                .orElse(null);
        String activeSeasonId = activeSeason != null ? activeSeason.getId().toString() : "";
        String activeSeasonName = activeSeason != null ? activeSeason.title() : "";

        // Several seasons show the same logo, and a conversion takes a browser.
        var copiedLogos = new java.util.HashMap<String, java.util.Optional<org.ctc.sitegen.model.SiteLogo>>();
        java.util.function.Function<String, org.ctc.sitegen.model.SiteLogo> logos = url -> copiedLogos.computeIfAbsent(url,
                logo -> java.util.Optional.ofNullable(SiteLogos.copy(uploadDir, logo, outPath, "assets", pngConverter, result))
                        .map(path -> new org.ctc.sitegen.model.SiteLogo(path, LogoVisibility.needsOutline(outPath.resolve(path))))).orElse(null);

        // Generate pages for each season
        var generatedSeasons = new ArrayList<Season>();
        var teamPages = new java.util.HashMap<UUID, java.util.Set<UUID>>();
        var playoffSeasons = new java.util.HashSet<UUID>();
        var seasonProfiles = new java.util.HashMap<Season, java.util.Map<org.ctc.domain.model.Driver, Team>>();
        for (var season : productionSeasons) {
            if (seasonPhaseService.findByType(season.getId(), org.ctc.domain.model.PhaseType.REGULAR).isEmpty()) {
                log.warn("Season {} has no regular phase and is left out of the website", season.getId());
                continue;
            }
            generatedSeasons.add(season);
            boolean hasPlayoff = !playoffRepository.findAllBySeasonId(season.getId()).isEmpty();
            if (hasPlayoff) playoffSeasons.add(season.getId());
            var profiles = new org.ctc.sitegen.model.GenerationContext(
                    outPath, season, activeSeasonId, activeSeasonName,
                    hasPlayoff,
                    new TeamLooks(seasonTeamRepository.findBySeasonId(season.getId()), logos),
                    java.util.Set.of());
            var ctx = profiles.withTeamPages(teamProfilePageGenerator.generate(profiles, result));
            teamPages.put(season.getId(), ctx.teamsWithPage());
            standingsPageGenerator.generate(ctx, result);
            driverRankingPageGenerator.generate(ctx, result);
            matchdaysPageGenerator.generateDetails(ctx, result);
            matchdaysPageGenerator.generateIndex(ctx, result);
            incidentPageGenerator.generate(ctx, result);
            infoPageGenerator.generate(ctx, result);
            playoffPageGenerator.generate(ctx, result);
            seasonProfiles.put(season, driverProfilePageGenerator.generate(ctx, result));
        }
        var nextEvent = calendarPageGenerator.generate(outPath, generatedSeasons, activeSeasonId, activeSeasonName, result);
        generateIndex(outPath, nextEvent, activeSeasonId, activeSeasonName, result);
        signupPageGenerator.generate(outPath, activeSeasonId, activeSeasonName, result);

        // Generate archive
        generateArchive(outPath, generatedSeasons, activeSeasonId, activeSeasonName, result);

        // Generate links page
        generateLinks(outPath, SiteLink.of(communityLinks.list()), activeSeasonId, activeSeasonName, result);
        generateNotFound(outPath, activeSeasonId, activeSeasonName, result);

        var chronological = generatedSeasons.stream().sorted(Season.CHRONOLOGICAL).toList();
        var currentLooks = new TeamLooks(chronological.stream()
                .flatMap(season -> seasonTeamRepository.findBySeasonId(season.getId()).stream()).toList(),
                logos);
        var driverRanking = driverRankingService.calculateAlltimeRanking(chronological.stream().map(Season::getId).toList());
        var driverFigures = driverStatsService.ranked(StatsPeriod.of(null, chronological, false), driverRanking);
        var careerDrivers = careerProfilePageGenerator.generateDrivers(outPath, chronological, driverFigures, seasonProfiles, activeSeasonId, activeSeasonName, result);
        var careerTeams = careerProfilePageGenerator.generateTeams(outPath, chronological, currentLooks, careerDrivers, teamPages, activeSeasonId,
                activeSeasonName, result);

        // Generate overview pages
        generateTeamsOverview(outPath, generatedSeasons, activeSeasonId, activeSeasonName, careerTeams, teamPages, currentLooks, result);
        generateDriversOverview(outPath, generatedSeasons, seasonProfiles, driverFigures, activeSeasonId, activeSeasonName, careerDrivers, careerTeams.keySet(), result);

        // Generate alltime pages (filtered to seasons with pages only)
        generateAlltimeStandings(outPath, generatedSeasons, activeSeasonId, activeSeasonName, careerTeams.keySet(), currentLooks, result);
        generateAlltimeDriverRanking(outPath, generatedSeasons, driverRanking, activeSeasonId, activeSeasonName, careerDrivers, result);

        statisticsPageGenerator.generate(outPath, chronological, playoffSeasons, careerDrivers, url -> SitePictures.copy(uploadDir, url, outPath, pngConverter, result),
                activeSeasonId, activeSeasonName, result);

        // Copy static assets
        copyAssets(outPath, result);
        // GitHub Pages lets browsers cache assets for 10 minutes, so changed assets need new URLs.
        SiteAssetVersions.apply(outPath, siteProperties.publicRoot());
    }

    private static void validate(Path staging) throws IOException {
        for (String required : List.of("index.html", "archive.html", "assets")) {
            if (!Files.exists(staging.resolve(required))) {
                throw new IOException("Generated site is incomplete: " + required + " is missing");
            }
        }
    }

    /**
     * Swaps the staged site in by renaming directories. An output directory on another file
     * store than its parent (a mount point) cannot be renamed; it gets the new files copied in,
     * and the files the new site no longer has are removed afterwards.
     */
    private static void publish(Path staging, Path target) throws IOException {
        if (!Files.exists(target)) {
            Files.move(staging, target, StandardCopyOption.ATOMIC_MOVE);
            return;
        }
        if (!Files.getFileStore(target).equals(Files.getFileStore(staging))) {
            copyInto(staging, target);
            return;
        }
        Path previous = previousOf(target);
        deleteTree(previous);
        Files.move(target, previous, StandardCopyOption.ATOMIC_MOVE);
        try {
            Files.move(staging, target, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            try {
                Files.move(previous, target, StandardCopyOption.ATOMIC_MOVE);
            } catch (IOException restoreFailure) {
                e.addSuppressed(restoreFailure);
            }
            throw e;
        }
        deleteTree(previous);
    }

    /** Copies the staged site over {@code target}, then deletes what the staged site does not contain. */
    static void copyInto(Path staging, Path target) throws IOException {
        try (var paths = Files.walk(staging)) {
            for (Path source : paths.toList()) {
                Path destination = target.resolve(staging.relativize(source));
                if (Files.isDirectory(source)) {
                    Files.createDirectories(destination);
                } else {
                    Files.copy(source, destination, StandardCopyOption.REPLACE_EXISTING);
                }
            }
        }
        try (var paths = Files.walk(target)) {
            for (Path existing : paths.sorted(Comparator.reverseOrder()).toList()) {
                if (!existing.equals(target) && !Files.exists(staging.resolve(target.relativize(existing)))) {
                    deleteTree(existing);
                }
            }
        }
    }

    private static Path previousOf(Path target) {
        return target.resolveSibling(target.getFileName() + ".previous");
    }

    /** Puts back the previous site when an earlier publish stopped between its two renames. */
    private static void restorePrevious(Path target) throws IOException {
        Path previous = previousOf(target);
        if (!Files.exists(target) && Files.isDirectory(previous)) {
            log.warn("Restoring the previous site from {}", previous);
            Files.move(previous, target, StandardCopyOption.ATOMIC_MOVE);
        }
    }

    private static void removeStaleStaging(Path target) throws IOException {
        String prefix = target.getFileName() + STAGING_INFIX;
        try (var siblings = Files.list(Objects.requireNonNull(target.getParent()))) {
            for (Path sibling : siblings.filter(p -> String.valueOf(p.getFileName()).startsWith(prefix)).toList()) {
                deleteTree(sibling);
            }
        }
    }

    private static void deleteTree(Path root) throws IOException {
        if (!Files.exists(root, LinkOption.NOFOLLOW_LINKS)) {
            return;
        }
        Files.walkFileTree(root, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                Files.delete(file);
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult postVisitDirectory(Path dir, IOException exc) throws IOException {
                if (exc != null) {
                    throw exc;
                }
                Files.delete(dir);
                return FileVisitResult.CONTINUE;
            }
        });
    }

    private void generateIndex(Path outPath, NextEventView nextEvent,
                                String activeSeasonId, String activeSeasonName, GenerationResult result) throws IOException {
        var ctx = new Context(Locale.ENGLISH);

        String videoId = youTubeScraperService.scrapeVideoId(
                siteProperties.getYoutubeChannelUrl(),
                siteProperties.getYoutubeVideoId());
        // Sanitise scraped videoId to prevent JS injection via a malformed scrape result.
        if (videoId != null && !videoId.matches("[a-zA-Z0-9_\\-]{1,20}")) {
            log.warn("Scraped videoId '{}' failed safety check, using the configured one", videoId);
            videoId = siteProperties.getYoutubeVideoId();
        }
        ctx.setVariable("videoId", videoId);
        ctx.setVariable("nextEvent", nextEvent);
        var now = Instant.now();
        ctx.setVariable("openSignup", seasonRepository.findBySignupOpenTrue().stream().filter(season -> season.acceptsSignups(now)).findFirst().orElse(null));

        ctx.setVariable("currentPage", "home");
        ctx.setVariable("seasonName", null);
        ctx.setVariable("breadcrumbCurrent", null);
        templateWriter.write("site/index", ctx, outPath.resolve("index.html"), outPath, activeSeasonId, activeSeasonName);
        result.incrementPages();
    }

    private void generateNotFound(Path outPath, String activeSeasonId, String activeSeasonName, GenerationResult result) throws IOException {
        var ctx = new Context(Locale.ENGLISH);
        ctx.setVariable("currentPage", "not-found");
        ctx.setVariable("seasonName", null);
        ctx.setVariable("breadcrumbCurrent", null);
        templateWriter.writeNotFound(ctx, outPath, activeSeasonId, activeSeasonName);
        result.incrementPages();
    }

    private void generateArchive(Path outPath, List<Season> allSeasons, String activeSeasonId,
                                   String activeSeasonName, GenerationResult result) throws IOException {
        var ctx = new Context(Locale.ENGLISH);
        var seasonEntries = allSeasons.stream()
                .sorted(java.util.Comparator
                        .comparingInt(Season::getYear).reversed()
                        .thenComparing(java.util.Comparator.comparingInt(Season::getNumber).reversed()))
                .map(this::buildSeasonEntry)
                .toList();
        ctx.setVariable("seasonEntries", seasonEntries);
        ctx.setVariable("currentPage", "archive");
        ctx.setVariable("seasonName", null);
        ctx.setVariable("breadcrumbCurrent", null);
        templateWriter.write("site/archive", ctx, outPath.resolve("archive.html"), outPath, activeSeasonId, activeSeasonName);
        result.incrementPages();
    }

    private void generateLinks(Path outPath, List<SiteLink> links,
                                String activeSeasonId, String activeSeasonName,
                                GenerationResult result) throws IOException {
        var ctx = new Context(Locale.ENGLISH);
        ctx.setVariable("links", links);
        ctx.setVariable("currentPage", "links");
        ctx.setVariable("seasonName", null);
        ctx.setVariable("breadcrumbCurrent", "Links");
        templateWriter.write("site/links", ctx, outPath.resolve("links.html"), outPath, activeSeasonId, activeSeasonName);
        result.incrementPages();
    }

    private void generateTeamsOverview(Path outPath, List<Season> generatedSeasons,
                                       String activeSeasonId, String activeSeasonName,
                                       java.util.Map<UUID, TeamStats> careers, java.util.Map<UUID, java.util.Set<UUID>> teamPages,
                                       TeamLooks currentLooks, GenerationResult result) throws IOException {
        var sortedSeasons = generatedSeasons.stream()
                .sorted(java.util.Comparator.comparing(Season::getYear).thenComparing(Season::getNumber))
                .toList();

        // Like the alltime standings, a sub-team counts for its parent and a replaced team for its successor.
        var seasonsByTeam = new java.util.LinkedHashMap<Team, java.util.LinkedHashSet<Season>>();
        var namesByTeam = new java.util.HashMap<Team, List<String>>();
        for (var season : sortedSeasons) {
            for (var st : seasonTeamRepository.findBySeasonId(season.getId())) {
                var team = season.activeTeam(st.getTeam()).getParentOrSelf();
                seasonsByTeam.computeIfAbsent(team, k -> new java.util.LinkedHashSet<>()).add(season);
                namesByTeam.computeIfAbsent(team, k -> new ArrayList<>(List.of(team.getShortName(), team.getName())))
                        .addAll(List.of(st.getTeam().getShortName(), st.getTeam().getName()));
            }
        }

        var order = List.copyOf(careers.keySet());
        var teamEntries = seasonsByTeam.entrySet().stream()
                .sorted(java.util.Comparator.comparingInt((java.util.Map.Entry<Team, java.util.LinkedHashSet<Season>> e) ->
                                careers.containsKey(e.getKey().getId()) ? order.indexOf(e.getKey().getId()) : order.size())
                        .thenComparing(e -> e.getKey().getShortName(), String.CASE_INSENSITIVE_ORDER))
                .map(e -> {
                    var team = e.getKey();
                    var id = team.getId();
                    String profileUrl = careers.containsKey(id) ? SiteAddresses.teamCareer(id) : sortedSeasons.reversed().stream()
                            .filter(season -> teamPages.get(season.getId()).contains(id)).findFirst()
                            .map(season -> SiteAddresses.inSeason(season.getId(), SiteAddresses.team(id))).orElse(null);
                    return new TeamOverviewEntry(team.getShortName(), currentLooks.of(team), profileUrl, careers.get(id),
                            idsOf(e.getValue()), search(namesByTeam.get(team), e.getValue()));
                })
                .toList();

        var seasonEntries = sortedSeasons.stream()
                .map(SiteGeneratorService::seasonTag)
                .toList();

        var ctx = new Context(Locale.ENGLISH);
        ctx.setVariable("teamEntries", teamEntries);
        ctx.setVariable("seasonEntries", seasonEntries);
        ctx.setVariable("currentPage", "teams");
        ctx.setVariable("seasonName", null);
        ctx.setVariable("breadcrumbCurrent", "Teams");
        templateWriter.write("site/teams", ctx, outPath.resolve("teams.html"), outPath, activeSeasonId, activeSeasonName);
        result.incrementPages();
    }

    private void generateDriversOverview(Path outPath, List<Season> generatedSeasons,
                                         java.util.Map<Season, java.util.Map<org.ctc.domain.model.Driver, Team>> seasonProfiles,
                                         java.util.Map<UUID, DriverStats> figures,
                                         String activeSeasonId, String activeSeasonName,
                                         java.util.Set<java.util.UUID> careers, java.util.Set<java.util.UUID> careerTeams,
                                         GenerationResult result) throws IOException {
        var sortedSeasons = generatedSeasons.stream()
                .sorted(java.util.Comparator.comparing(Season::getYear).thenComparing(Season::getNumber))
                .toList();

        var driverToSeasonTeams = new java.util.LinkedHashMap<org.ctc.domain.model.Driver, java.util.List<SeasonDriverInfo>>();
        for (var season : sortedSeasons) {
            seasonProfiles.get(season).forEach((driver, team) -> driverToSeasonTeams
                    .computeIfAbsent(driver, k -> new java.util.ArrayList<>()).add(new SeasonDriverInfo(season, team)));
        }

        var driverEntries = driverToSeasonTeams.entrySet().stream()
                .map(e -> {
                    var driver = e.getKey();
                    var infos = e.getValue();
                    var latestInfo = infos.getLast();
                    String profileUrl = careers.contains(driver.getId()) ? SiteAddresses.driverCareer(driver.getId())
                            : SiteAddresses.inSeason(latestInfo.season().getId(), SiteAddresses.driver(driver.getId()));
                    var current = latestInfo.team() == null ? null : latestInfo.season().activeTeam(latestInfo.team());
                    String teamName = current == null ? "" : current.getShortName();
                    // Alltime pages exist for organisations, so a sub-team links its parent.
                    var team = current == null ? null : current.getParentOrSelf();
                    var names = new ArrayList<>(List.of(driver.getPsnId()));
                    infos.stream().map(SeasonDriverInfo::team).filter(Objects::nonNull)
                            .forEach(raced -> names.addAll(List.of(raced.getShortName(), raced.getName(),
                                    raced.getParentOrSelf().getShortName(), raced.getParentOrSelf().getName())));
                    if (current != null) names.addAll(List.of(teamName, current.getName(), team.getName()));
                    return new DriverOverviewEntry(
                            driver.getPsnId(),
                            teamName,
                            team != null && careerTeams.contains(team.getId()) ? SiteAddresses.teamCareer(team.getId()) : null,
                            profileUrl,
                            figures.get(driver.getId()),
                            idsOf(infos.stream().map(SeasonDriverInfo::season).toList()),
                            search(names, infos.stream().map(SeasonDriverInfo::season).toList())
                    );
                })
                .sorted(java.util.Comparator.comparingInt(DriverOverviewEntry::points).reversed()
                        .thenComparing(DriverOverviewEntry::psnId, String.CASE_INSENSITIVE_ORDER))
                .toList();

        var seasonEntries = sortedSeasons.stream()
                .map(SiteGeneratorService::seasonTag)
                .toList();

        var ctx = new Context(Locale.ENGLISH);
        ctx.setVariable("driverEntries", driverEntries);
        ctx.setVariable("seasonEntries", seasonEntries);
        ctx.setVariable("currentPage", "drivers");
        ctx.setVariable("seasonName", null);
        ctx.setVariable("breadcrumbCurrent", "Drivers");
        templateWriter.write("site/drivers", ctx, outPath.resolve("drivers.html"), outPath, activeSeasonId, activeSeasonName);
        result.incrementPages();
    }

    private void generateAlltimeStandings(Path outPath, List<Season> generatedSeasons,
                                           String activeSeasonId, String activeSeasonName,
                                           java.util.Set<java.util.UUID> careers,
                                           TeamLooks currentLooks, GenerationResult result) throws IOException {
        var ctx = new Context(Locale.ENGLISH);
        var standings = standingsService.calculateAlltimeStandings(generatedSeasons);

        // Build teamUrls linking to latest season profile (root-relative paths)
        var sortedSeasons = generatedSeasons.stream()
                .sorted(java.util.Comparator.comparing(Season::getYear).thenComparing(Season::getNumber).reversed())
                .toList();
        var teamUrls = new java.util.HashMap<java.util.UUID, String>();
        for (var s : standings) {
            var teamId = s.getTeam().getId();
            if (careers.contains(teamId)) {
                teamUrls.put(teamId, SiteAddresses.teamCareer(teamId));
                continue;
            }
            for (var season : sortedSeasons) {
                if (regularStandings(season).stream().anyMatch(st -> st.getTeam().getId().equals(teamId))) {
                    teamUrls.put(teamId, SiteAddresses.inSeason(season.getId(), SiteAddresses.team(teamId)));
                    break;
                }
            }
        }

        ctx.setVariable("teamLooks", currentLooks.of(standings.stream().map(StandingsService.TeamStanding::getTeam).toList()));
        ctx.setVariable("standings", standings);
        ctx.setVariable("teamUrls", teamUrls);
        ctx.setVariable("currentPage", "alltime-standings");
        ctx.setVariable("seasonName", null);
        ctx.setVariable("breadcrumbCurrent", "Alltime Standings");
        templateWriter.write("site/alltime-standings", ctx, outPath.resolve("alltime-standings.html"), outPath,
                activeSeasonId, activeSeasonName);
        result.incrementPages();
    }

    private void generateAlltimeDriverRanking(Path outPath, List<Season> generatedSeasons,
                                               List<DriverRankingService.DriverRanking> driverRanking,
                                               String activeSeasonId, String activeSeasonName,
                                               java.util.Set<java.util.UUID> careers, GenerationResult result) throws IOException {
        var ctx = new Context(Locale.ENGLISH);

        // Build driverUrls (latest season profile) and driverTeamsMap (all teams per driver)
        var chronologicalSeasons = generatedSeasons.stream()
                .sorted(java.util.Comparator.comparing(Season::getYear).thenComparing(Season::getNumber))
                .toList();
        var driverUrls = new java.util.HashMap<java.util.UUID, String>();
        var driverTeamsMap = new java.util.HashMap<java.util.UUID, java.util.List<String>>();
        for (var season : chronologicalSeasons) {
            var seasonDrivers = seasonDriverRepository.findBySeasonId(season.getId());
            for (var sd : seasonDrivers) {
                var driverId = sd.getDriver().getId();
                var teamName = sd.getTeam().getParentOrSelf().getShortName();
                driverTeamsMap.computeIfAbsent(driverId, k -> new java.util.ArrayList<>());
                if (!driverTeamsMap.get(driverId).contains(teamName)) {
                    driverTeamsMap.get(driverId).add(teamName);
                }
                // Latest season wins for the profile link
                driverUrls.put(driverId, SiteAddresses.inSeason(season.getId(), SiteAddresses.driver(driverId)));
            }
        }

        careers.forEach(driverId -> driverUrls.put(driverId, SiteAddresses.driverCareer(driverId)));
        ctx.setVariable("driverRanking", driverRanking);
        ctx.setVariable("driverUrls", driverUrls);
        ctx.setVariable("driverTeamsMap", driverTeamsMap);
        ctx.setVariable("currentPage", "alltime-driver-ranking");
        ctx.setVariable("seasonName", null);
        ctx.setVariable("breadcrumbCurrent", "Alltime Driver Ranking");
        templateWriter.write("site/alltime-driver-ranking", ctx, outPath.resolve("alltime-driver-ranking.html"), outPath,
                activeSeasonId, activeSeasonName);
        result.incrementPages();
    }

    /** The table of a season with pages, which always has a regular phase. */
    private List<StandingsService.TeamStanding> regularStandings(Season season) {
        var regular = seasonPhaseService.findByType(season.getId(), org.ctc.domain.model.PhaseType.REGULAR).orElseThrow();
        return standingsService.calculateStandings(regular.getId(), null);
    }

    private void copyAssets(Path outPath, GenerationResult result) throws IOException {
        var assetsDir = outPath.resolve("assets");
        Files.createDirectories(assetsDir);

        var resolver = new PathMatchingResourcePatternResolver();
        Resource[] resources;
        try {
            resources = resolver.getResources("classpath:static/site/**/*");
        } catch (IOException e) {
            log.warn("No static site assets found: {}", e.getMessage());
            return;
        }

        String prefix = "static/site/";
        for (Resource resource : resources) {
			if (!resource.isReadable()) {
				continue;
			}

            String uri = resource.getURI().toString();
            int idx = uri.indexOf(prefix);
			if (idx < 0) {
				continue;
			}

            String relativePath = uri.substring(idx + prefix.length());
			if (relativePath.isEmpty()) {
				continue;
			}

            Path target = assetsDir.resolve(relativePath);
            // NP: target = assetsDir.resolve(non-empty-path) — always multi-component, parent non-null.
            // See config/spotbugs-exclude.xml SiteGeneratorService.copyAssets NP_NULL entry.
            Files.createDirectories(target.getParent());
            try (InputStream is = resource.getInputStream()) {
                Files.copy(is, target, StandardCopyOption.REPLACE_EXISTING);
            }
        }
        log.debug("Copied assets to {}", assetsDir);
    }

    /**
     * startDate/endDate live on the REGULAR SeasonPhase, not on Season; pre-computed here
     * so {@code archive.html} does not need SpEL traversal logic. {@code champion} is null while the title is open.
     */
    record SeasonEntry(Season season, String id, String url, String title, String search, java.time.LocalDate startDate, java.time.LocalDate endDate,
                       String champion) {
        public String championNote() { return "Champion: " + champion; }
    }

    /**
     * Builds a SeasonEntry, pulling startDate/endDate from the REGULAR SeasonPhase. If no
     * REGULAR phase exists, the dates default to {@code null} (the archive template guards
     * both fields with {@code th:if}).
     */
    private SeasonEntry buildSeasonEntry(Season s) {
        var regular = seasonPhaseService.findByType(s.getId(), org.ctc.domain.model.PhaseType.REGULAR);
        var startDate = regular.map(org.ctc.domain.model.SeasonPhase::getStartDate).orElse(null);
        var endDate = regular.map(org.ctc.domain.model.SeasonPhase::getEndDate).orElse(null);
        var champion = teamStatsService.champion(s.getId());
        return new SeasonEntry(s, s.getId().toString(), SiteAddresses.season(s.getId()).standings(), s.title(),
                search(champion.map(team -> List.of(team.getName(), team.getShortName())).orElse(List.of()), List.of(s)), startDate, endDate,
                champion.map(Team::getName).orElse(null));
    }

    /** What the search field of a list matches: the names of the row and the title, short name, year and number of its seasons. */
    private static String search(List<String> names, java.util.Collection<Season> seasons) {
        var words = new java.util.LinkedHashSet<>(names);
        seasons.forEach(season -> words.addAll(List.of(season.title(), season.getName(), String.valueOf(season.getYear()), "#" + season.getNumber())));
        return String.join(" ", words).toLowerCase(Locale.ENGLISH);
    }

    public record DriverEntry(String psnId, String driverProfileUrl, int totalPoints) {}

    /** {@code profileUrl} is null for a team without any page, {@code figures} for one outside the alltime standings. */
    record TeamOverviewEntry(String shortName, TeamLook look, String profileUrl, TeamStats figures, String seasonIds, String search) {
        public int points() { return figures == null ? 0 : figures.matchPoints(); }
        public int played() { return figures == null ? 0 : figures.played(); }
        public int wins() { return figures == null ? 0 : figures.wins(); }
        public int draws() { return figures == null ? 0 : figures.draws(); }
        public int losses() { return figures == null ? 0 : figures.losses(); }
        public String winRate() { return (figures == null ? 0 : figures.winRate()) + "%"; }
        public int titles() { return figures == null ? 0 : figures.titles(); }
    }

    /** {@code teamUrl} is null for a team without a page, {@code figures} for a driver outside the alltime ranking. */
    record DriverOverviewEntry(String psnId, String teamName, String teamUrl,
                               String profileUrl, DriverStats figures, String seasonIds, String search) {
        public int points() { return figures == null ? 0 : figures.points(); }
        public double averagePoints() { return figures == null ? 0 : figures.averagePoints(); }
        public int races() { return figures == null ? 0 : figures.races(); }
        public int wins() { return figures == null ? 0 : figures.wins(); }
        public int fastestLaps() { return figures == null ? 0 : figures.fastestLaps(); }
        public int poles() { return figures == null ? 0 : figures.poles(); }
    }

    record SeasonTag(String id, String title) {}

    private static SeasonTag seasonTag(Season season) {
        return new SeasonTag(season.getId().toString(), season.title());
    }

    private static String idsOf(java.util.Collection<Season> seasons) {
        return String.join(" ", seasons.stream().map(season -> season.getId().toString()).toList());
    }

    record SeasonDriverInfo(Season season, Team team) {}

    public static class GenerationResult {
        private int pagesGenerated;
        private SitePublicationService.Snapshot snapshot;
        public SitePublicationService.Snapshot getSnapshot() { return snapshot; }
        private final java.util.List<String> errors = new java.util.ArrayList<>();
        private final java.util.List<String> warnings = new java.util.ArrayList<>();

        private boolean browserFailed;

        void setBrowserFailed() { browserFailed = true; }
        boolean isBrowserFailed() { return browserFailed; }
        public void incrementPages() { pagesGenerated++; }
        public void addError(String error) { errors.add(error); }
        public int getPagesGenerated() { return pagesGenerated; }
        public java.util.List<String> getErrors() { return java.util.Collections.unmodifiableList(errors); }
        public boolean hasErrors() { return !errors.isEmpty(); }
        public void addWarning(String warning) { warnings.add(warning); }
        public java.util.List<String> getWarnings() { return java.util.Collections.unmodifiableList(warnings); }
    }
}
