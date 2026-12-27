package org.ctc.admin.dto;

import java.util.List;
import org.ctc.discord.service.GuildMemberSearch.MemberHit;

/** The people a Discord search found, or a message that says why there are none. */
public record MemberSearchAnswer(List<MemberHit> members, String message) {

    public MemberSearchAnswer {
        members = List.copyOf(members);
    }

    public static MemberSearchAnswer of(List<MemberHit> members) {
        return new MemberSearchAnswer(members, members.isEmpty() ? "No member's username or nickname starts with this text." : "");
    }

    public static MemberSearchAnswer failed(String message) {
        return new MemberSearchAnswer(List.of(), message);
    }
}
