package org.ctc.admin.dto;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.ctc.domain.model.PickDecisionKind;
import org.ctc.domain.model.PickState;

public final class MatchdayPickView {
    public static final String DEADLINE_PASSED = "Deadline passed";
    private MatchdayPickView() { }
    public record Choice(UUID id, String label) { }
    public record DayGroup(String label, List<Choice> matchdays) { }
    public record Row(UUID raceId, UUID seasonId, UUID matchdayId, String label, String season, String matchday,
                      PickState state, long version, Integer revisionNumber, Integer approvedRevisionNumber, String deadline, String deadlineState,
                      boolean matchdayOpen, boolean manualClosed, String teamEditing, boolean targetValid,
                      List<PickReviewForm.Action> actions, boolean submittedAfterApproval, String deadlineOverridePath) {
        public Row { actions = List.copyOf(actions); }
        public boolean approved() { return state == PickState.APPROVED; }
        public String approvalNote() {
            if (approved()) return actions.isEmpty() ? null : "The team cannot change approved picks. Return them to allow a correction, or edit the race settings yourself.";
            if (!submittedAfterApproval) return null;
            return (state == PickState.RETURNED ? "Management returned the approved picks. " : "The team submitted a new revision after approval. ")
                    + "The race keeps its settings until you approve again.";
        }
        public boolean returnNeedsException() { return DEADLINE_PASSED.equals(deadlineState) && actions.contains(PickReviewForm.Action.RETURN); }
        public String stateLabel() { return submittedAfterApproval ? state + " after approval" : state.name(); }
    }
    public record Overview(UUID seasonId, UUID matchdayId, PickState state, List<Choice> seasons, List<DayGroup> matchdayGroups, List<Row> rows) {
        public Overview { seasons = List.copyOf(seasons); matchdayGroups = List.copyOf(matchdayGroups); rows = List.copyOf(rows); }
    }
    public record Value(String label, String value) { }
    public record Comparison(String label, String existing, String submitted, boolean changed) { }
    public record Revision(int number, long version, String author, Instant confirmedAt, List<Value> values) {
        public Revision { values = List.copyOf(values); }
    }
    public record Decision(PickDecisionKind kind, long version, String actor, String reason, Instant decidedAt, List<Value> correction) {
        public Decision { correction = List.copyOf(correction); }
    }
    public record Publication(String state, Long version, List<String> fields, UUID batchId, boolean pending) {
        public Publication { fields = List.copyOf(fields); }
    }
    public record Detail(Row row, String fingerprint, boolean requiresReplacement, String returnReason, List<Comparison> comparison,
                         List<Revision> revisions, List<Decision> decisions, String generation, Publication publication) {
        public Detail { comparison = List.copyOf(comparison); revisions = List.copyOf(revisions); decisions = List.copyOf(decisions); }
    }
}
