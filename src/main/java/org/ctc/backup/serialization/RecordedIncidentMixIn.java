package org.ctc.backup.serialization;

import com.fasterxml.jackson.annotation.JsonIdentityInfo;
import com.fasterxml.jackson.annotation.JsonIdentityReference;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.ObjectIdGenerators;
import org.ctc.domain.model.Race;
import org.ctc.domain.model.Team;

@JsonIdentityInfo(generator = ObjectIdGenerators.PropertyGenerator.class, property = "id")
@JsonIgnoreProperties({"hibernateLazyInitializer", "handler"})
public abstract class RecordedIncidentMixIn {
    @JsonIdentityReference(alwaysAsId = true)
    abstract Race getRace();

    @JsonIdentityReference(alwaysAsId = true)
    abstract Team getReportingTeam();

    @JsonIgnore
    abstract boolean isDecided();
}
