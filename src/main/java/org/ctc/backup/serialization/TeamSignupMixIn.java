package org.ctc.backup.serialization;

import com.fasterxml.jackson.annotation.JsonIdentityInfo;
import com.fasterxml.jackson.annotation.JsonIdentityReference;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.ObjectIdGenerators;
import java.util.List;
import org.ctc.domain.model.Season;
import org.ctc.domain.model.SeasonTeam;
import org.ctc.domain.model.TeamSignupPerson;

@JsonIdentityInfo(generator = ObjectIdGenerators.PropertyGenerator.class, property = "id")
@JsonIgnoreProperties({"hibernateLazyInitializer", "handler"})
public abstract class TeamSignupMixIn {
    @JsonIdentityReference(alwaysAsId = true)
    abstract Season getSeason();

    @JsonIdentityReference(alwaysAsId = true)
    abstract SeasonTeam getSeasonTeam();

    @JsonIgnore
    abstract List<TeamSignupPerson> getPeople();
}
