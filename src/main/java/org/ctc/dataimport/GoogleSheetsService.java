package org.ctc.dataimport;

import static org.springframework.util.StringUtils.hasText;

import com.google.api.client.googleapis.javanet.GoogleNetHttpTransport;
import com.google.api.client.json.gson.GsonFactory;
import com.google.api.services.sheets.v4.Sheets;
import com.google.api.services.sheets.v4.SheetsScopes;
import com.google.api.services.sheets.v4.model.ValueRange;
import com.google.auth.http.HttpCredentialsAdapter;
import com.google.auth.oauth2.GoogleCredentials;
import jakarta.annotation.PostConstruct;
import java.io.FileInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import lombok.extern.slf4j.Slf4j;
import org.ctc.dataimport.exception.GoogleApiException;
import org.ctc.dataimport.exception.GoogleApiExceptionMapper;
import org.ctc.integration.OutboundPolicy;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

@Slf4j
@Service
public class GoogleSheetsService {

	private static final String APPLICATION_NAME = "CTC Manager";
	private static final Pattern SPREADSHEET_URL_PATTERN =
			Pattern.compile("https://docs\\.google\\.com/spreadsheets/d/([a-zA-Z0-9_-]+)");
	private static final Pattern SPREADSHEET_ID_PATTERN =
			Pattern.compile("^[a-zA-Z0-9_-]+$");

	private final OutboundPolicy outboundPolicy;
	private final String credentialsPath;
	private Sheets sheetsClient;

	public GoogleSheetsService(OutboundPolicy outboundPolicy, @Value("${google.sheets.credentials-path:}") String credentialsPath) {
		this.outboundPolicy = outboundPolicy;
		this.credentialsPath = credentialsPath;
	}

	@PostConstruct
	void logAvailability() {
		if (!outboundPolicy.isEnabled()) {
			log.info("Google Sheets integration is disabled for this instance");
		} else if (isAvailable()) {
			log.info("Google Sheets integration available (credentials: {})", credentialsPath);
		} else {
			log.info("Google Sheets integration not available (no credentials configured)");
		}
	}

	public boolean isAvailable() {
		return outboundPolicy.isEnabled()
				&& hasText(credentialsPath)
				&& Files.exists(Path.of(credentialsPath));
	}

	/**
	 * Reads a cell range from a Google Spreadsheet.
	 *
	 * @param spreadsheetId the spreadsheet ID
	 * @param range         the A1 notation range (e.g. "Sheet1!A1:E10")
	 * @return list of rows, each row being a list of cell values
	 */
	public List<List<Object>> readRange(String spreadsheetId, String range) throws GoogleApiException {
		var client = getSheetsClient();
		try {
			ValueRange response = client.spreadsheets().values()
					.get(spreadsheetId, range)
					.execute();
			List<List<Object>> values = response.getValues();
			return values != null ? values : List.of();
		} catch (IOException e) {
			throw GoogleApiExceptionMapper.from(e);
		}
	}

	/**
	 * Reads a cell range from a specific sheet in a Google Spreadsheet.
	 *
	 * @param spreadsheetId the spreadsheet ID
	 * @param sheetName     the sheet name (e.g. "Race 1")
	 * @param range         the A1 notation range (e.g. "A:H")
	 * @return list of rows, each row being a list of cell values
	 */
	public List<List<Object>> readRangeFromSheet(String spreadsheetId, String sheetName, String range) throws GoogleApiException {
		String fullRange = sheetName + "!" + range;
		return readRange(spreadsheetId, fullRange);
	}

	/** Reads the same columns of several sheets with one request, in the order of the names. */
	public List<List<List<Object>>> readColumns(String spreadsheetId, List<String> sheetNames, String columns) throws GoogleApiException {
		var client = getSheetsClient();
		var ranges = sheetNames.stream().map(name -> "'" + name.replace("'", "''") + "'!" + columns).toList();
		try {
			return client.spreadsheets().values().batchGet(spreadsheetId).setRanges(ranges).execute().getValueRanges().stream()
					.map(range -> range.getValues() == null ? List.<List<Object>>of() : range.getValues()).toList();
		} catch (IOException e) {
			throw GoogleApiExceptionMapper.from(e);
		}
	}

	/**
	 * Lists all sheet names in a spreadsheet.
	 *
	 * @param spreadsheetId the spreadsheet ID
	 * @return list of sheet names in order
	 */
	public List<String> getSheetNames(String spreadsheetId) throws GoogleApiException {
		var client = getSheetsClient();
		try {
			var spreadsheet = client.spreadsheets().get(spreadsheetId).execute();
			return spreadsheet.getSheets().stream()
					.map(sheet -> sheet.getProperties().getTitle())
					.collect(Collectors.toList());
		} catch (IOException e) {
			throw GoogleApiExceptionMapper.from(e);
		}
	}

	/**
	 * Filters sheet names to return race sheets for import.
	 * Defensive approach: tries to find sheets with "Race" in name first,
	 * but if none found, falls back to using any sheet (excluding "Overall").
	 * This ensures single-tab sheets work regardless of tab naming.
	 *
	 * @param sheetNames list of all sheet names
	 * @return filtered list of race sheet names for import
	 */
	public List<String> filterRaceSheets(List<String> sheetNames) {
		// First try: find sheets with "Race" in the name (multi-race scenario)
		var raceSheets = sheetNames.stream()
				.filter(name -> name.toLowerCase().contains("race") && !name.toLowerCase().contains("overall"))
				.collect(Collectors.toList());

		// Fallback: if no "Race" sheets found, use any sheet except "Overall"
		// This handles single-tab sheets with arbitrary names
		if (raceSheets.isEmpty()) {
			raceSheets = sheetNames.stream()
					.filter(name -> !name.toLowerCase().contains("overall"))
					.collect(Collectors.toList());
		}

		return raceSheets;
	}

	/**
	 * Extracts the spreadsheet ID from a Google Sheets URL or returns the input
	 * if it already looks like a bare spreadsheet ID.
	 *
	 * @param url a Google Sheets URL or bare spreadsheet ID
	 * @return the extracted spreadsheet ID
	 * @throws IllegalArgumentException if the URL format is not recognized
	 */
	public String extractSpreadsheetId(String url) {
		if (!hasText(url)) {
			throw new IllegalArgumentException("URL must not be null or blank");
		}

		var trimmed = url.trim();

		if (trimmed.contains("/spreadsheets/d/e/")) {
			throw new IllegalArgumentException("This is a published link. Use the address of the spreadsheet itself, "
					+ "as shown in the browser while editing it");
		}

		// Try URL pattern first
		var matcher = SPREADSHEET_URL_PATTERN.matcher(trimmed);
		if (matcher.find()) {
			return matcher.group(1);
		}

		// Check if it's a bare spreadsheet ID
		if (SPREADSHEET_ID_PATTERN.matcher(trimmed).matches()) {
			return trimmed;
		}

		throw new IllegalArgumentException("Invalid Google Sheets URL or ID: " + url);
	}

	private synchronized Sheets getSheetsClient() throws GoogleApiException {
		try {
			outboundPolicy.requireEnabled();
		} catch (IOException exception) {
			throw GoogleApiExceptionMapper.from(exception);
		}
		if (sheetsClient == null) {
			if (!isAvailable()) {
				throw new IllegalStateException(
						"Google Sheets credentials not configured or file not found");
			}
			try (var credentialsStream = new FileInputStream(credentialsPath)) {
				GoogleCredentials credentials = GoogleCredentials
						.fromStream(credentialsStream)
						.createScoped(SheetsScopes.SPREADSHEETS_READONLY);

				sheetsClient = new Sheets.Builder(
						GoogleNetHttpTransport.newTrustedTransport(),
						GsonFactory.getDefaultInstance(),
						new HttpCredentialsAdapter(credentials))
						.setApplicationName(APPLICATION_NAME)
						.build();

				log.info("Google Sheets API client initialized");
			} catch (GeneralSecurityException e) {
				throw GoogleApiExceptionMapper.from(e);
			} catch (IOException e) {
				throw GoogleApiExceptionMapper.from(e);
			}
		}
		return sheetsClient;
	}
}
