package org.ctc.dataimport;

import java.util.Locale;
import java.util.regex.Pattern;
import org.ctc.domain.model.RaceOutcome;

/** A position cell that may name an outcome: {@code 5}, {@code 11 DNF} or {@code DNS}. */
record ImportedPosition(String position, RaceOutcome outcome) {
    private static final Pattern DNF = Pattern.compile("(\\S+)\\s+DNF");

    static ImportedPosition parse(String cell) {
        var value = cell.strip().toUpperCase(Locale.ROOT);
        if (value.equals("DNS")) return new ImportedPosition("0", RaceOutcome.DNS);
        var dnf = DNF.matcher(value);
        return dnf.matches() ? new ImportedPosition(dnf.group(1), RaceOutcome.DNF) : new ImportedPosition(cell, RaceOutcome.FINISHED);
    }

    /** A DNS needs none of the cells behind it, which a spreadsheet leaves out when they are empty. */
    static boolean isDns(String cell) { return parse(cell).outcome() == RaceOutcome.DNS; }

    boolean started() { return outcome.isPlaced(); }
}
