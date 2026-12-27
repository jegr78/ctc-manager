package org.ctc.discord.service;

import static org.springframework.util.StringUtils.hasText;

import java.util.List;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.ctc.discord.DiscordRestClient;
import org.ctc.discord.DiscordRestClient.GuildMember;
import org.ctc.discord.exception.DiscordApiException;
import org.ctc.discord.repository.DiscordGlobalConfigRepository;
import org.ctc.domain.exception.BusinessRuleException;
import org.springframework.stereotype.Service;

/** Finds people on the configured Discord server. Neither the text nor a name reaches a log or an exception. */
@Slf4j
@Service
@RequiredArgsConstructor
public class GuildMemberSearch {

    private static final int MAX_HITS = 20;
    private static final int MAX_TEXT = 64;

    private final DiscordRestClient discord;
    private final DiscordGlobalConfigRepository configs;

    /** A person on the server with the name shown there. */
    public record MemberHit(String userId, String username, String displayName) {
        private static MemberHit of(GuildMember member) {
            var user = member.user();
            String globalName = hasText(user.globalName()) ? user.globalName() : user.username();
            return new MemberHit(user.id(), user.username(), hasText(member.nick()) ? member.nick() : globalName);
        }

        @Override
        public String toString() {
            return "MemberHit[opaque]";
        }
    }

    /**
     * The first people whose username or nickname starts with the text, without bots. A leading @ is ignored.
     *
     * @throws BusinessRuleException when the text is blank or too long or no server is configured
     */
    public List<MemberHit> search(String prefix) throws DiscordApiException {
        String entered = prefix == null ? "" : prefix.strip();
        String text = entered.startsWith("@") ? entered.substring(1).strip() : entered;
        if (text.isEmpty()) throw new BusinessRuleException("Enter the beginning of a username or nickname.");
        if (text.length() > MAX_TEXT) throw new BusinessRuleException("Enter at most " + MAX_TEXT + " characters.");
        var config = configs.findFirstByOrderByIdAsc();
        if (config == null || !hasText(config.getGuildId())) {
            throw new BusinessRuleException("Enter the Guild ID in the Discord settings first.");
        }
        try {
            return discord.searchGuildMembers(config.getGuildId(), text, MAX_HITS).stream()
                    .filter(member -> member.user() != null && !Boolean.TRUE.equals(member.user().bot())).map(MemberHit::of).toList();
        } catch (DiscordApiException failure) {
            log.warn("Member search failed: category={}", failure.category());
            throw failure;
        }
    }
}
