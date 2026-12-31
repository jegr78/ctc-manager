package org.ctc.backup.serialization;

import com.fasterxml.jackson.databind.module.SimpleModule;
import org.ctc.discord.model.DiscordGlobalConfig;
import org.ctc.discord.model.DiscordPost;
import org.ctc.domain.model.*;
import org.springframework.stereotype.Component;

@Component
public class BackupSerializationModule extends SimpleModule {

    public BackupSerializationModule() {
        super("BackupSerializationModule");
        setMixInAnnotation(RacePenaltyRevision.class, RacePenaltyRevisionMixIn.class);
        setMixInAnnotation(RaceDisqualificationRevision.class, RaceDisqualificationRevisionMixIn.class);
        setMixInAnnotation(IncidentRulingPublication.class, IncidentRulingPublicationMixIn.class);
        setMixInAnnotation(IncidentRuling.class, IncidentRulingMixIn.class);
        setMixInAnnotation(IncidentRulingRevision.class, IncidentRulingRevisionMixIn.class);
        setMixInAnnotation(IncidentDelivery.class, IncidentDeliveryMixIn.class);
        setMixInAnnotation(IncidentThreadPublication.class, IncidentThreadPublicationMixIn.class);
        setMixInAnnotation(IncidentMatchContext.class, IncidentMatchContextMixIn.class);
        setMixInAnnotation(IncidentReportWindow.class, IncidentReportWindowMixIn.class);
        setMixInAnnotation(IncidentReport.class, IncidentReportMixIn.class);
        setMixInAnnotation(IncidentReportRevision.class, IncidentReportRevisionMixIn.class);
        setMixInAnnotation(IncidentReportEvent.class, IncidentReportEventMixIn.class);
        setMixInAnnotation(PickPublicationAttempt.class, PickPublicationAttemptMixIn.class);
        setMixInAnnotation(PickPublicationSnapshot.class, PickPublicationSnapshotMixIn.class);
        setMixInAnnotation(TeamPickChannelBinding.class, TeamPickChannelBindingMixIn.class);
        setMixInAnnotation(MatchdayPick.class, MatchdayPickMixIn.class);
        setMixInAnnotation(MatchdayPickRevision.class, MatchdayPickRevisionMixIn.class);
        setMixInAnnotation(MatchdayPickDecision.class, MatchdayPickDecisionMixIn.class);
        setMixInAnnotation(LineupSubmission.class, LineupSubmissionMixIn.class);
        setMixInAnnotation(CarImage.class, CarImageMixIn.class);
        setMixInAnnotation(org.ctc.domain.model.MusicTrack.class, MusicTrackMixIn.class);
        setMixInAnnotation(org.ctc.domain.model.InfoGraphic.class, InfoGraphicMixIn.class);
        setMixInAnnotation(org.ctc.domain.model.PowerRanking.class, PowerRankingMixIn.class);
        setMixInAnnotation(org.ctc.domain.model.RecordedIncident.class, RecordedIncidentMixIn.class);
        setMixInAnnotation(org.ctc.domain.model.CommunityLink.class, CommunityLinkMixIn.class);
        setMixInAnnotation(RosterRequest.class, RosterRequestMixIn.class);
        setMixInAnnotation(TeamSignup.class, TeamSignupMixIn.class);
        setMixInAnnotation(TeamSignupPerson.class, TeamSignupPersonMixIn.class);
        setMixInAnnotation(SeasonTeamPerson.class, SeasonTeamPersonMixIn.class);
        setMixInAnnotation(TrackImage.class, TrackImageMixIn.class);
        setMixInAnnotation(LineupSubmissionRevision.class, LineupSubmissionRevisionMixIn.class);
        setMixInAnnotation(LineupWindowEvent.class, LineupWindowEventMixIn.class);
        setMixInAnnotation(Car.class, CarMixIn.class);
        setMixInAnnotation(Track.class, TrackMixIn.class);
        setMixInAnnotation(RaceScoring.class, RaceScoringMixIn.class);
        setMixInAnnotation(MatchScoring.class, MatchScoringMixIn.class);
        setMixInAnnotation(Driver.class, DriverMixIn.class);
        setMixInAnnotation(PsnAlias.class, PsnAliasMixIn.class);
        setMixInAnnotation(Team.class, TeamMixIn.class);
        setMixInAnnotation(Season.class, SeasonMixIn.class);
        setMixInAnnotation(SeasonCarPoolEntry.class, SeasonCarPoolEntryMixIn.class);
        setMixInAnnotation(SeasonCarPoolClause.class, SeasonCarPoolClauseMixIn.class);
        setMixInAnnotation(SeasonCarPoolMember.class, SeasonCarPoolMemberMixIn.class);
        setMixInAnnotation(SeasonPhase.class, SeasonPhaseMixIn.class);
        setMixInAnnotation(SeasonPhaseGroup.class, SeasonPhaseGroupMixIn.class);
        setMixInAnnotation(PhaseTeam.class, PhaseTeamMixIn.class);
        setMixInAnnotation(SeasonTeam.class, SeasonTeamMixIn.class);
        setMixInAnnotation(SeasonDriver.class, SeasonDriverMixIn.class);
        setMixInAnnotation(Playoff.class, PlayoffMixIn.class);
        setMixInAnnotation(PlayoffRound.class, PlayoffRoundMixIn.class);
        setMixInAnnotation(PlayoffMatchup.class, PlayoffMatchupMixIn.class);
        setMixInAnnotation(PlayoffSeed.class, PlayoffSeedMixIn.class);
        setMixInAnnotation(Matchday.class, MatchdayMixIn.class);
        setMixInAnnotation(Match.class, MatchMixIn.class);
        setMixInAnnotation(Race.class, RaceMixIn.class);
        setMixInAnnotation(RaceLineup.class, RaceLineupMixIn.class);
        setMixInAnnotation(RaceResult.class, RaceResultMixIn.class);
        setMixInAnnotation(RaceSettings.class, RaceSettingsMixIn.class);
        setMixInAnnotation(RaceAttachment.class, RaceAttachmentMixIn.class);
        setMixInAnnotation(DiscordGlobalConfig.class, DiscordGlobalConfigMixIn.class);
        setMixInAnnotation(DiscordPost.class, DiscordPostMixIn.class);
    }
}
