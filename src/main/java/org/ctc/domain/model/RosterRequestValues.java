package org.ctc.domain.model;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.ctc.domain.service.SignupText;

/** The values of a roster request and the rules every stored one must meet. */
public record RosterRequestValues(RosterRequestKind kind, boolean hasDriver, String psnId, String displayName, int position, String channelId,
                                  String submittedBy, Instant submittedAt, RosterRequestStatus status, String decidedBy, Instant decidedAt, String reason) {

    public static final int MIN_PSN_ID = 3;
    public static final int MAX_PSN_ID = 16;
    public static final int MAX_DECIDED_BY = 128;
    public static final int MAX_REASON = 300;

    public static RosterRequestValues of(RosterRequest request) {
        return new RosterRequestValues(request.getKind(), request.getDriver() != null, request.getPsnId(), request.getDisplayName(), request.getPosition(),
                request.getChannelId(), request.getSubmittedBy(), request.getSubmittedAt(), request.getStatus(), request.getDecidedBy(),
                request.getDecidedAt(), request.getReason());
    }

    /** The broken rules by field name, without any value. */
    public List<String> problems() {
        var problems = new ArrayList<String>();
        subject(problems);
        if (psnId != null && (psnId.length() < MIN_PSN_ID || psnId.length() > MAX_PSN_ID || !psnId.equals(psnId.strip()))) problems.add("has an invalid psnId");
        if (displayName != null && displayName.length() > LineupPayload.MAX_NAME) problems.add("has an invalid displayName");
        if (position < 0) problems.add("has an invalid position");
        if (!SignupText.isDiscordId(channelId)) problems.add("has an invalid channelId");
        if (!SignupText.isDiscordId(submittedBy)) problems.add("has an invalid submittedBy");
        if (!isTime(submittedAt)) problems.add("has an invalid submittedAt");
        decision(problems);
        return problems;
    }

    private void subject(List<String> problems) {
        if (kind == RosterRequestKind.ADD) {
            if (!hasDriver && psnId == null) problems.add("needs a driver or a psnId");
            return;
        }
        if (!hasDriver) problems.add("needs a driver");
        boolean rename = kind == RosterRequestKind.RENAME;
        if (rename && psnId == null) problems.add("needs a psnId");
        if (!rename && psnId != null) problems.add("must not have a psnId");
    }

    private void decision(List<String> problems) {
        if (status == RosterRequestStatus.OPEN) {
            if (decidedBy != null || decidedAt != null || reason != null) problems.add("is open but has decision data");
            return;
        }
        if (!isTime(decidedAt)) problems.add("needs a valid decidedAt");
        boolean known = status == RosterRequestStatus.WITHDRAWN ? SignupText.isDiscordId(decidedBy)
                : decidedBy != null && !decidedBy.isBlank() && decidedBy.length() <= MAX_DECIDED_BY;
        if (!known) problems.add("needs a valid decidedBy");
        if (status != RosterRequestStatus.REJECTED) {
            if (reason != null) problems.add("must not have a reason");
        } else if (reason == null || reason.isBlank() || reason.length() > MAX_REASON) {
            problems.add("needs a reason of 1 to " + MAX_REASON + " characters");
        }
    }

    private static boolean isTime(Instant time) {
        return time != null && SignupWindow.isPlausible(time);
    }
}
