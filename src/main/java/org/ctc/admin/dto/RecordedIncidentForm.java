package org.ctc.admin.dto;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.ctc.domain.incidents.RecordedIncidentValues;
import org.springframework.format.annotation.DateTimeFormat;

@Getter
@Setter
@NoArgsConstructor
public class RecordedIncidentForm {

    private UUID raceId;
    private UUID reportingTeamId;
    private Integer number;
    /** The number the empty form offered; unchanged, the incident takes the next free one at that time. */
    private Integer suggestedNumber;
    private String location;
    /** The ticked drivers of the lineup; a driver without a tick leaves a gap. */
    private List<String> drivers = new ArrayList<>();
    private String involvedDrivers;
    private String description;
    private String analysis;
    private String decision;
    @DateTimeFormat(iso = DateTimeFormat.ISO.DATE)
    private LocalDate decisionDate;
    private String evidenceLinks;
    private String sourceUrl;

    public boolean isTicked(String driver) {
        return drivers.contains(driver);
    }

    public Integer chosenNumber() {
        return number != null && number.equals(suggestedNumber) ? null : number;
    }

    /** Moves ticked drivers that the page no longer offers to the other drivers. */
    public void keepUnlisted(List<String> offered) {
        var gone = drivers.stream().filter(Objects::nonNull).filter(driver -> !offered.contains(driver)).toList();
        if (gone.isEmpty()) return;
        involvedDrivers = Stream.concat(Stream.of(involvedDrivers == null ? "" : involvedDrivers.strip()), gone.stream())
                .filter(driver -> !driver.isEmpty()).collect(Collectors.joining("\n"));
        drivers = new ArrayList<>(drivers.stream().filter(offered::contains).toList());
    }

    public RecordedIncidentValues values() {
        String everyone = Stream.concat(drivers.stream(), Stream.of(involvedDrivers == null ? "" : involvedDrivers))
                .filter(Objects::nonNull).collect(Collectors.joining("\n"));
        return RecordedIncidentValues.of(location, everyone, description, analysis, decision, decisionDate, evidenceLinks, sourceUrl);
    }
}
