package org.ctc.discord.service;

import static org.springframework.util.StringUtils.hasText;

import jakarta.annotation.PreDestroy;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import org.ctc.backup.lock.ImportLockService;
import org.ctc.discord.DiscordRestClient;
import org.ctc.discord.repository.DiscordGlobalConfigRepository;
import org.ctc.discord.service.BackgroundNotices.Notice;
import org.ctc.domain.model.SignupStatus;
import org.ctc.domain.model.TeamSignup;
import org.ctc.domain.repository.TeamSignupRepository;
import org.ctc.domain.service.PickSessionEpoch;
import org.ctc.domain.service.TeamSignupReceived;
import org.ctc.integration.OutboundPolicy;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

/** Announces a stored team signup in the configured channel, in the background so that the applicant never waits for Discord. */
@Component
public class SignupNotifier {

    private final DiscordGlobalConfigRepository configs;
    private final TeamSignupRepository signups;
    private final BackgroundNotices notices;

    @Autowired
    public SignupNotifier(OutboundPolicy outbound, DiscordGlobalConfigRepository configs, TeamSignupRepository signups, DiscordRestClient discord,
                          PlatformTransactionManager transactions, ImportLockService imports, PickSessionEpoch epoch) {
        this(outbound, configs, signups, discord, transactions, imports, epoch, singleThread());
    }

    SignupNotifier(OutboundPolicy outbound, DiscordGlobalConfigRepository configs, TeamSignupRepository signups, DiscordRestClient discord,
                   PlatformTransactionManager transactions, ImportLockService imports, PickSessionEpoch epoch, Executor executor) {
        this.configs = configs;
        this.signups = signups;
        this.notices = new BackgroundNotices("signup", outbound, discord, transactions, imports, epoch, executor);
    }

    static ExecutorService singleThread() {
        return BackgroundNotices.singleThread("signup");
    }

    @PreDestroy
    void shutdown() {
        notices.shutdown();
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onSignupReceived(TeamSignupReceived event) {
        String subject = "team signup " + event.signupId();
        notices.send(subject, () -> notice(subject, event.signupId()));
    }

    /** Empty when no channel is configured or the signup is gone. */
    private List<Notice> notice(String subject, UUID signupId) {
        var config = configs.findFirstByOrderByIdAsc();
        if (config == null || !hasText(config.getSignupChannelId())) return List.of();
        return signups.findById(signupId).stream()
                .map(signup -> new Notice(subject, BackgroundNotices.nonce(signupId), config.getSignupChannelId(), content(signup))).toList();
    }

    private String content(TeamSignup signup) {
        // Strangers choose the name, and inline code shows links, mentions and markup as plain text.
        return "New team signup: `" + signup.getName().replace('`', '\'') + "` for " + signup.getSeason().getDisplayLabel()
                + ". Open signups: " + signups.countByStatus(SignupStatus.OPEN);
    }
}
