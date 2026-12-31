package org.ctc.discord.service;

import static org.ctc.discord.picks.PickInteractionViews.escape;
import static org.springframework.util.StringUtils.hasText;

import jakarta.annotation.PreDestroy;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.ctc.backup.lock.ImportLockService;
import org.ctc.discord.DiscordRestClient;
import org.ctc.discord.repository.DiscordGlobalConfigRepository;
import org.ctc.discord.service.BackgroundNotices.Notice;
import org.ctc.domain.model.RosterRequest;
import org.ctc.domain.model.RosterRequestKind;
import org.ctc.domain.model.RosterRequestStatus;
import org.ctc.domain.model.TeamPickChannelBinding;
import org.ctc.domain.picks.RosterView;
import org.ctc.domain.repository.RosterRequestRepository;
import org.ctc.domain.repository.SeasonDriverRepository;
import org.ctc.domain.repository.TeamPickChannelBindingRepository;
import org.ctc.domain.service.DriverOrganisationRule;
import org.ctc.domain.service.PickSessionEpoch;
import org.ctc.domain.service.RosterDecided;
import org.ctc.domain.service.RosterRequestsReceived;
import org.ctc.integration.OutboundPolicy;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

/** Tells management about new roster requests and the teams about decisions. */
@Component
public class RosterNotifier {

    private static final int MESSAGE_LIMIT = 2000;

    private final DiscordGlobalConfigRepository configs;
    private final RosterRequestRepository requests;
    private final TeamPickChannelBindingRepository bindings;
    private final SeasonDriverRepository registrations;
    private final DriverOrganisationRule organisations;
    private final BackgroundNotices notices;

    @Autowired
    public RosterNotifier(DiscordGlobalConfigRepository configs, RosterRequestRepository requests, TeamPickChannelBindingRepository bindings,
                          SeasonDriverRepository registrations, DriverOrganisationRule organisations, OutboundPolicy outbound, DiscordRestClient discord,
                          PlatformTransactionManager transactions, ImportLockService imports, PickSessionEpoch epoch) {
        this(configs, requests, bindings, registrations, organisations, new BackgroundNotices("roster", outbound, discord, transactions, imports, epoch,
                BackgroundNotices.singleThread("roster")));
    }

    RosterNotifier(DiscordGlobalConfigRepository configs, RosterRequestRepository requests, TeamPickChannelBindingRepository bindings,
                   SeasonDriverRepository registrations, DriverOrganisationRule organisations, BackgroundNotices notices) {
        this.configs = configs;
        this.requests = requests;
        this.bindings = bindings;
        this.registrations = registrations;
        this.organisations = organisations;
        this.notices = notices;
    }

    @PreDestroy
    void shutdown() {
        notices.shutdown();
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onReceived(RosterRequestsReceived event) {
        String subject = "roster batch " + event.batchId();
        notices.send(subject, () -> toManagement(subject, event.batchId()));
    }

    /** Decisions are announced outside a transaction, where only {@code fallbackExecution} lets this listener run. */
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onDecided(RosterDecided event) {
        notices.send(subject(event.requestIds()), () -> toTeams(event.requestIds()));
    }

    /** Empty when no channel is configured or the requests are gone. */
    private List<Notice> toManagement(String subject, UUID batchId) {
        var config = configs.findFirstByOrderByIdAsc();
        if (config == null || !hasText(config.getSignupChannelId())) return List.of();
        var sent = requests.findByBatchIdOrderByPosition(batchId);
        if (sent.isEmpty()) return List.of();
        var first = sent.getFirst();
        String content = "New roster requests: `" + first.getTeam().getShortName().replace('`', '\'') + "` for " + first.getSeason().getDisplayLabel()
                + ", " + sent.size() + (sent.size() == 1 ? " change" : " changes")
                + ". Open roster requests: " + requests.countByStatus(RosterRequestStatus.OPEN);
        return List.of(new Notice(subject, BackgroundNotices.nonce(batchId), config.getSignupChannelId(), content));
    }

    /** The decided requests by the channel they came from, without those whose channel no longer belongs to their team in that season. */
    private List<Notice> toTeams(List<UUID> requestIds) {
        var config = configs.findFirstByOrderByIdAsc();
        if (config == null || !hasText(config.getGuildId())) return List.of();
        var byChannel = requests.findByIdInOrderBySubmittedAtAscPositionAsc(requestIds).stream().filter(request -> isBound(config.getGuildId(), request))
                .collect(Collectors.groupingBy(request -> List.of(request.getSeason().getId(), request.getChannelId()), LinkedHashMap::new,
                        Collectors.toList())).values();
        return byChannel.stream().flatMap(decided -> toTeam(decided).stream()).toList();
    }

    private boolean isBound(String guildId, RosterRequest request) {
        var season = request.getSeason();
        return bindings.findBySeasonIdAndGuildIdAndChannelId(season.getId(), guildId, request.getChannelId())
                .map(TeamPickChannelBinding::getTeam).filter(bound -> organisations.sameEntrant(season, bound, request.getTeam())).isPresent();
    }

    private List<Notice> toTeam(List<RosterRequest> decided) {
        var first = decided.getFirst();
        var lines = new ArrayList<String>();
        lines.add("Roster of " + escape(first.getSeason().activeTeam(first.getTeam()).getParentOrSelf().getShortName()) + " for " + escape(first.getSeason().title()));
        decided.forEach(request -> lines.add(line(request)));
        var parts = parts(lines);
        String subject = subject(decided.stream().map(RosterRequest::getId).toList());
        String nonce = BackgroundNotices.nonce(first.getId());
        return IntStream.range(0, parts.size()).mapToObj(part ->
                new Notice(subject, part == 0 ? nonce : nonce + "-" + part, first.getChannelId(), parts.get(part))).toList();
    }

    private String line(RosterRequest request) {
        boolean approved = request.getStatus() == RosterRequestStatus.APPROVED;
        String words = escape(approved && request.getKind() == RosterRequestKind.RENAME ? "PSN ID changed to " + request.getPsnId()
                : RosterView.Request.of(request).words() + sentAs(request));
        String sign = switch (request.getKind()) {
            case ADD -> "+ ";
            case REMOVE -> "- ";
            case RENAME, BRING_BACK -> "";
        };
        return sign + words + ": " + (approved ? "approved" + effect(request) : "rejected: " + escape(request.getReason().replaceAll("\\s+", " ")));
    }

    /** The PSN ID the team typed for a new driver, if management linked a driver with another one. */
    private static String sentAs(RosterRequest request) {
        boolean linked = request.getKind() == RosterRequestKind.ADD && request.getDriver() != null && request.getPsnId() != null
                && !request.getPsnId().equals(request.getDriver().getPsnId());
        return linked ? " (sent as " + request.getPsnId() + ")" : "";
    }

    /** What an approved removal did, or nothing if the driver is in a roster again. */
    private String effect(RosterRequest request) {
        if (request.getKind() != RosterRequestKind.REMOVE) return "";
        return registrations.findBySeasonIdAndDriverId(request.getSeason().getId(), request.getDriver().getId())
                .map(registration -> registration.isInRoster() ? "" : ", no longer active").orElse(", left the roster");
    }

    private static List<String> parts(List<String> lines) {
        var parts = new ArrayList<String>();
        var part = new StringBuilder(lines.getFirst());
        for (var line : lines.subList(1, lines.size())) {
            if (part.length() + 1 + line.length() >= MESSAGE_LIMIT) {
                parts.add(part.toString());
                part = new StringBuilder(line);
            } else {
                part.append('\n').append(line);
            }
        }
        parts.add(part.toString());
        return parts;
    }

    private static String subject(List<UUID> requestIds) {
        return "roster requests " + requestIds;
    }
}
