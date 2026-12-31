package org.ctc.discord.service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Collection;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.ctc.discord.DiscordRestClient;
import org.ctc.discord.exception.DiscordApiException;
import org.ctc.discord.exception.DiscordNotFoundException;
import org.ctc.discord.repository.DiscordGlobalConfigRepository;
import org.springframework.stereotype.Service;

/** The names of members on the configured Discord server. Neither a name nor an ID reaches a log. */
@Slf4j
@Service
@RequiredArgsConstructor
public class GuildMemberNames {

    private static final Duration KEPT = Duration.ofHours(1);
    private static final int MAX_LOOKUPS = 10;

    private final DiscordRestClient discord;
    private final DiscordGlobalConfigRepository configs;
    private final Clock clock;
    private final Map<Member, Known> known = new ConcurrentHashMap<>();

    private record Member(String guildId, String userId) {}

    /** {@code name} is null for somebody who left the server. */
    private record Known(String name, Instant until) {}

    /** The names by Discord ID, without the members that Discord does not name now. */
    public Map<String, String> of(Collection<String> userIds) {
        var config = configs.findFirstByOrderByIdAsc();
        if (config == null || config.getGuildId() == null || config.getGuildId().isBlank()) return Map.of();
        var now = clock.instant();
        known.values().removeIf(entry -> !entry.until().isAfter(now));
        var members = userIds.stream().distinct().map(id -> new Member(config.getGuildId(), id)).toList();
        lookUp(members.stream().filter(member -> !known.containsKey(member)).limit(MAX_LOOKUPS).toList(), now.plus(KEPT));
        var names = new HashMap<String, String>();
        for (var member : members) {
            var entry = known.get(member);
            if (entry != null && entry.name() != null) names.put(member.userId(), entry.name());
        }
        return names;
    }

    /** Ends at the first failure, so that a page waits for Discord only once. */
    private void lookUp(Collection<Member> members, Instant until) {
        for (var member : members) {
            try {
                var found = discord.fetchGuildMember(member.guildId(), member.userId());
                if (found == null || found.user() == null) return;
                known.put(member, new Known(GuildMemberSearch.MemberHit.of(found).displayName(), until));
            } catch (DiscordNotFoundException left) {
                known.put(member, new Known(null, until));
            } catch (DiscordApiException failure) {
                log.warn("Member names are not available: category={}", failure.category());
                return;
            }
        }
    }
}
