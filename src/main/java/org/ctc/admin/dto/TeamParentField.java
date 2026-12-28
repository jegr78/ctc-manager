package org.ctc.admin.dto;

import java.util.List;

/**
 * What the team page shows for the parent team.
 *
 * @param refusal      why the team cannot get a parent, or null when the field can be used
 * @param pastResults  what a change does to stored results, or null for a team without any
 * @param chosenEffects what else changes with exactly the chosen parent; empty without such effects
 */
public record TeamParentField(List<SignupTeamOptions.Option> parents, String refusal, String pastResults, List<String> chosenEffects) {
}
