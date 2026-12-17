package org.ctc.dataimport;

import java.util.Locale;
import java.util.Set;

/** Reads the fastest-lap cell of a CSV or Sheets scorecard. */
final class FastestLapMarker {

	private static final Set<String> SET = Set.of("true", "1", "yes", "ja", "x", "✓");

	private FastestLapMarker() {
	}

	static boolean isSet(Object cell) {
		if (cell instanceof Boolean flag) {
			return flag;
		}
		return cell != null && SET.contains(cell.toString().trim().toLowerCase(Locale.ROOT));
	}
}
