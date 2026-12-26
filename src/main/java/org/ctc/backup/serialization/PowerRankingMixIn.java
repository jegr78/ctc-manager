package org.ctc.backup.serialization;

import com.fasterxml.jackson.annotation.JsonIdentityInfo;
import com.fasterxml.jackson.annotation.JsonIdentityReference;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.ObjectIdGenerators;
import org.ctc.domain.model.Matchday;
import org.ctc.domain.model.PlayoffRound;
import org.ctc.domain.model.Season;

@JsonIdentityInfo(generator = ObjectIdGenerators.PropertyGenerator.class, property = "id")
@JsonIgnoreProperties({"hibernateLazyInitializer", "handler"})
public abstract class PowerRankingMixIn {
    @JsonIdentityReference(alwaysAsId = true)
    abstract Season getSeason();

    @JsonIdentityReference(alwaysAsId = true)
    abstract Matchday getMatchday();

    @JsonIdentityReference(alwaysAsId = true)
    abstract PlayoffRound getPlayoffRound();
}
