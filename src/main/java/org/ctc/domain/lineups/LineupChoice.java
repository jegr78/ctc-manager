package org.ctc.domain.lineups;

import java.util.Locale;
import java.util.UUID;
import org.ctc.domain.model.Driver;
import org.ctc.domain.model.LineupPayload;

/** A driver a team may field, or with a null {@code driverId} a new one it proposed before. */
public record LineupChoice(UUID driverId, String psnId, String displayName, String label) {

    public static LineupChoice known(Driver driver, String team) {
        return of(LineupPayload.Entry.known(driver), team);
    }

    public static LineupChoice of(LineupPayload.Entry entry, String note) {
        return new LineupChoice(entry.driverId(), entry.psnId(), entry.displayName(), entry.label() + " · " + note);
    }

    /** Identifies the choice in a dialog. */
    public String key() { return driverId != null ? driverId.toString() : "new:" + psnId.toLowerCase(Locale.ROOT); }

    public LineupPayload.Entry entry() { return new LineupPayload.Entry(driverId, psnId, displayName); }
}
