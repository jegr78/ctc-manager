package org.ctc.discord.service;

import static org.springframework.util.StringUtils.hasText;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.ctc.discord.DiscordRestClient;
import org.ctc.discord.DiscordRestClient.ListedMember;
import org.ctc.discord.exception.DiscordApiException;
import org.ctc.discord.exception.DiscordAuthException;
import org.ctc.discord.exception.DiscordMissingPermissionsException;
import org.ctc.discord.repository.DiscordGlobalConfigRepository;
import org.ctc.integration.OutboundPolicy;
import org.springframework.stereotype.Service;

/** Lists the people on the configured Discord server for one page view. It stores nothing, and no name or ID reaches a log. */
@Slf4j
@Service
@RequiredArgsConstructor
public class GuildMemberDirectory {

    private static final int MAX_PAGES = 20;

    private final DiscordRestClient discord;
    private final DiscordGlobalConfigRepository configs;
    private final OutboundPolicy outbound;

    /** {@code names} holds every name of the person, {@code displayName} the one the server shows. */
    public record Member(String userId, String username, String displayName, Set<String> names, Set<String> roleIds) {
        public Member {
            names = Set.copyOf(names);
            roleIds = Set.copyOf(roleIds);
        }

        /** The display name, with the username if it differs. */
        public String label() {
            return displayName.equals(username) ? username : displayName + " (" + username + ")";
        }

        @Override
        public String toString() {
            return "Member[opaque]";
        }
    }

    /** {@code problem} says why there are no members, null if Discord named them. */
    public record Listing(List<Member> members, String problem) {
        public Listing { members = List.copyOf(members); }
    }

    /** Everybody except bots. Needs the Server Members intent and calls Discord, so never inside a transaction. */
    public Listing load() {
        var config = configs.findFirstByOrderByIdAsc();
        if (!outbound.isEnabled() || config == null || !hasText(config.getGuildId())) return without("Discord is not connected, so there are no suggestions");
        var members = new ArrayList<Member>();
        String after = "0";
        try {
            for (int page = 0; page < MAX_PAGES; page++) {
                var listed = discord.listGuildMembers(config.getGuildId(), after);
                listed.stream().filter(member -> !Boolean.TRUE.equals(member.user().bot())).map(GuildMemberDirectory::member).forEach(members::add);
                if (listed.size() < DiscordRestClient.MEMBER_PAGE) break;
                after = listed.getLast().user().id();
            }
            return new Listing(members, null);
        } catch (DiscordApiException failure) {
            log.warn("The member list is not available: category={}", failure.category());
            boolean refused = failure instanceof DiscordMissingPermissionsException || failure instanceof DiscordAuthException auth && auth.isMissingAccess();
            return without(refused ? "Discord does not show the member list. Switch on \"Server Members Intent\" for the bot in the Developer Portal"
                    : "Discord did not answer, so there are no suggestions");
        }
    }

    private static Listing without(String problem) {
        return new Listing(List.of(), problem);
    }

    private static Member member(ListedMember listed) {
        var user = listed.user();
        String shown = hasText(listed.nick()) ? listed.nick() : hasText(user.globalName()) ? user.globalName() : user.username();
        var names = Stream.of(user.username(), user.globalName(), listed.nick()).filter(name -> hasText(name)).collect(Collectors.toUnmodifiableSet());
        return new Member(user.id(), user.username(), shown, names, listed.roles() == null ? Set.of() : new HashSet<>(listed.roles()));
    }
}
