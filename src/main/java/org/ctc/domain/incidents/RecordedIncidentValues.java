package org.ctc.domain.incidents;

import java.net.URI;
import java.net.URISyntaxException;
import java.time.LocalDate;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.ctc.domain.exception.RecordedIncidentException;

/** The checked values of a recorded incident; a blank value is null and every line break is a single line feed. */
public record RecordedIncidentValues(String location, String involvedDrivers, String description, String analysis,
                                     String decision, LocalDate decisionDate, String evidenceLinks, String sourceUrl) {

	public static final int MAX_LOCATION = 200;
	public static final int MAX_DRIVERS = 2000;
	public static final int MAX_TEXT = 4000;
	public static final int MAX_LINK = 500;
	public static final int MAX_LINKS = 4000;
	public static final int MAX_NUMBER = 9999;
	public static final String NO_NUMBER = "This match has no free number up to " + MAX_NUMBER + ".";

	private static final Pattern LINE_BREAK = Pattern.compile("\\R");
	private static final Pattern UNSTORABLE = Pattern.compile("[\\p{Cc}\\p{Cs}&&[^\\n\\t]]");
	private static final Pattern REFERENCE = Pattern.compile("[\\x21-\\x7E]{1," + MAX_LINK + "}");
	private static final Set<String> SOURCE = Set.of("https");
	private static final Set<String> EVIDENCE = Set.of("http", "https");

	/** Checks the values as a person or a file wrote them; the errors carry the component names as fields. */
	public static RecordedIncidentValues of(String location, String involvedDrivers, String description, String analysis,
	                                        String decision, LocalDate decisionDate, String evidenceLinks, String sourceUrl) {
		var errors = new LinkedHashMap<String, String>();
		String place = text(errors, "location", "The location", location, MAX_LOCATION);
		if (place != null) place = place.replaceAll("\\s+", " ");
		String drivers = lines(text(errors, "involvedDrivers", "The involved drivers", involvedDrivers, MAX_DRIVERS));
		String report = text(errors, "description", "The description", description, MAX_TEXT);
		if (report == null) errors.putIfAbsent("description", "Describe what was reported.");
		String findings = text(errors, "analysis", "The analysis", analysis, MAX_TEXT);
		String ruling = text(errors, "decision", "The decision", decision, MAX_TEXT);
		if (decisionDate != null && ruling == null) errors.putIfAbsent("decisionDate", "A decision date needs a decision.");
		if (decisionDate != null && (decisionDate.getYear() < 2000 || decisionDate.getYear() > 2099)) {
			errors.put("decisionDate", "The decision date must be between 2000 and 2099.");
		}
		String links = links(errors, evidenceLinks);
		String source = sourceUrl == null || sourceUrl.isBlank() ? null : link(sourceUrl.strip(), SOURCE);
		if (source == null && sourceUrl != null && !sourceUrl.isBlank()) {
			errors.put("sourceUrl", "This is not a valid web address. Enter one https link with at most " + MAX_LINK + " characters.");
		}
		if (!errors.isEmpty()) throw new RecordedIncidentException(errors);
		return new RecordedIncidentValues(place, drivers, report, findings, ruling, decisionDate, links, source);
	}

	private static String text(Map<String, String> errors, String field, String label, String value, int limit) {
		if (value == null) return null;
		String text = UNSTORABLE.matcher(LINE_BREAK.matcher(value).replaceAll("\n")).replaceAll("").strip();
		if (text.length() > limit) errors.put(field, label + " can have at most " + limit + " characters.");
		return text.isEmpty() ? null : text;
	}

	private static String lines(String text) {
		return text == null ? null : text.lines().map(String::strip).filter(line -> !line.isEmpty())
				.distinct().collect(Collectors.joining("\n"));
	}

	private static String links(Map<String, String> errors, String value) {
		if (value == null || value.isBlank()) return null;
		var links = new LinkedHashSet<String>();
		for (String line : value.lines().map(String::strip).filter(line -> !line.isEmpty()).toList()) {
			String link = link(line, EVIDENCE);
			if (link == null) {
				errors.put("evidenceLinks", "A line is not a valid web address. Enter one http or https link per line, each with at most " + MAX_LINK + " characters.");
				return null;
			}
			links.add(link);
		}
		String joined = String.join("\n", links);
		if (joined.length() > MAX_LINKS) errors.put("evidenceLinks", "The evidence links can have at most " + MAX_LINKS + " characters together.");
		return joined;
	}

	/** The link in ASCII, or null when it is no plain web address with one of the schemes. */
	private static String link(String value, Set<String> schemes) {
		if (value.length() > MAX_LINK) return null;
		try {
			var uri = new URI(value);
			if (uri.getScheme() == null || !schemes.contains(uri.getScheme().toLowerCase(java.util.Locale.ROOT))
					|| uri.getHost() == null || uri.getRawUserInfo() != null) return null;
			String link = uri.toASCIIString();
			return link.length() > MAX_LINK ? null : link;
		} catch (URISyntaxException invalid) {
			return null;
		}
	}

	/** Whether the text can identify an imported incident: visible ASCII characters without a space. */
	public static boolean isReference(String value) {
		return value != null && REFERENCE.matcher(value).matches();
	}

	/** The number after the highest one, else the lowest free one, or null when a match has them all. */
	public static Integer nextNumber(Collection<Integer> taken) {
		int next = taken.stream().mapToInt(Integer::intValue).max().orElse(0) + 1;
		if (next <= MAX_NUMBER) return next;
		var numbers = Set.copyOf(taken);
		return IntStream.rangeClosed(1, MAX_NUMBER).boxed().filter(number -> !numbers.contains(number)).findFirst().orElse(null);
	}

	/** Whether both texts name the same drivers in any order. */
	public static boolean sameDrivers(String first, String second) {
		return Set.copyOf(split(first)).equals(Set.copyOf(split(second)));
	}

	/** Names no text, because reports and rulings do not belong in a log. */
	@Override
	public String toString() {
		return "RecordedIncidentValues[redacted]";
	}

	/** The stored lines as a list. */
	public static List<String> split(String lines) {
		return lines == null ? List.of() : lines.lines().toList();
	}
}
