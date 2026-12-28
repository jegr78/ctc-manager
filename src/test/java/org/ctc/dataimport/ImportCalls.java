package org.ctc.dataimport;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.ctc.dataimport.CsvImportService.ImportDecisions;
import org.ctc.dataimport.CsvImportService.ImportPreview;
import org.ctc.dataimport.CsvImportService.ImportResult;
import org.ctc.dataimport.exception.ImportRejectedException;

/** Imports like the page does: it reads the state of the preview first and sends it with the decisions. */
public final class ImportCalls {

	private ImportCalls() {
	}

	public static ImportResult execute(CsvImportService imports, List<ImportPreview> previews, Map<String, UUID> confirmedMatches,
	                                   Set<String> createNewDrivers, boolean overwrite) {
		return imports.executeImport(previews, new ImportDecisions(confirmedMatches, createNewDrivers, Map.of(), overwrite, state(imports, previews)));
	}

	/** The state the preview would carry, or an empty one if it shows a rejection instead. */
	public static String state(CsvImportService imports, List<ImportPreview> previews) {
		try {
			return imports.inspectTarget(previews).state();
		} catch (ImportRejectedException rejected) {
			return "";
		}
	}
}
