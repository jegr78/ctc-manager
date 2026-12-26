package org.ctc.domain.model;

/** How a driver's race ended; only a disqualification is stored apart from the others, with its own history. */
public enum RaceOutcome {
    FINISHED("Finished"), DNF("DNF"), DNS("DNS"), DSQ("DSQ");

    private final String label;

    RaceOutcome(String label) { this.label = label; }

    public String getLabel() { return label; }

    /** Whether the finishing position brings race points unless the result says otherwise. */
    public boolean scoresByDefault() { return this == FINISHED || this == DNF; }

    public boolean isPlaced() { return this != DNS; }
}
