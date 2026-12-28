package org.ctc.admin.dto;

import java.util.List;

/**
 * What the team page shows for the parent team.
 *
 * @param refusal      why the team cannot get a parent, or null when the field can be used
 * @param pastResults  what a change does to stored results, or null for a team without any
 * @param sharedSeasons what the chosen parent loses in seasons in which it takes part itself, or null without such a season
 */
public record TeamParentField(List<SignupTeamOptions.Option> parents, String refusal, String pastResults, String sharedSeasons) {
}
