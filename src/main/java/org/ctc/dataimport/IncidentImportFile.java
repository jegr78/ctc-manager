package org.ctc.dataimport;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.json.JsonMapper;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.time.DateTimeException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.ctc.domain.exception.BusinessRuleException;
import org.ctc.domain.exception.RecordedIncidentException;
import org.ctc.domain.incidents.RecordedIncidentValues;

/** Reads the JSON file of the incident import; every entry carries its own problems. */
final class IncidentImportFile {

    static final int MAX_BYTES = 1024 * 1024;
    static final int MAX_ENTRIES = 500;

    private static final Set<String> TEXTS = Set.of("season", "matchday", "match", "reportingTeam", "location", "description", "analysis",
            "decision", "decisionDate", "sourceLink", "reference");
    private static final Set<String> NUMBERS = Set.of("race", "number");
    private static final Set<String> LISTS = Set.of("involvedDrivers", "evidenceLinks");
    private static final Map<String, String> FILE_FIELDS = Map.of("sourceUrl", "sourceLink");
    private static final JsonMapper JSON = JsonMapper.builder().enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).build();

    /** One entry; {@code race} is null when the file names no number, {@code values} when they are refused. */
    record Entry(String season, String matchday, String match, Integer race, Integer number, String reportingTeam, String reference,
                 RecordedIncidentValues values, List<String> problems) {
        Entry { problems = List.copyOf(problems); }
        @Override public String toString() { return "Entry[" + reference + "]"; }
    }

    private IncidentImportFile() {
    }

    /** The text of an uploaded file, which must be UTF-8. */
    static String text(byte[] content) {
        try {
            String text = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(content)).toString();
            return text.startsWith("\uFEFF") ? text.substring(1) : text;
        } catch (CharacterCodingException unreadable) {
            throw new BusinessRuleException("The file is not saved as UTF-8");
        }
    }

    static List<Entry> read(String json) {
        if (json == null || json.isBlank()) throw new BusinessRuleException("Choose a file with incidents");
        if (json.getBytes(StandardCharsets.UTF_8).length > MAX_BYTES) {
            throw new BusinessRuleException("The file is larger than 1 MB. Split it, for example by season");
        }
        var incidents = tree(json).get("incidents");
        if (incidents == null || !incidents.isArray() || incidents.isEmpty()) {
            throw new BusinessRuleException("The file needs a list named \"incidents\" with at least one entry");
        }
        if (incidents.size() > MAX_ENTRIES) throw new BusinessRuleException("The file has more than " + MAX_ENTRIES + " incidents");
        var entries = new ArrayList<Entry>();
        incidents.forEach(node -> entries.add(entry(node)));
        return entries;
    }

    private static JsonNode tree(String json) {
        try {
            var root = JSON.readTree(json);
            if (root.isObject()) return root;
        } catch (JsonProcessingException unreadable) {
            var place = unreadable.getLocation();
            throw new BusinessRuleException("The file is not valid JSON" + (place == null ? "" : ", see line " + place.getLineNr()));
        }
        throw new BusinessRuleException("The file must hold one JSON object");
    }

    private static Entry entry(JsonNode node) {
        var problems = new ArrayList<String>();
        var texts = new LinkedHashMap<String, String>();
        var fields = node.fieldNames();
        while (fields.hasNext()) {
            String field = fields.next();
            var value = node.get(field);
            if (NUMBERS.contains(field)) {
                if (!value.isNull() && number(node, field) == null) problems.add("\"" + field + "\" must be a number from 1 to " + RecordedIncidentValues.MAX_NUMBER);
            } else if (TEXTS.contains(field)) {
                if (value.isTextual()) texts.put(field, value.textValue());
                else if (!value.isNull()) problems.add("\"" + field + "\" must be a text");
            } else if (LISTS.contains(field)) {
                list(field, value, texts, problems);
            } else {
                problems.add("Unknown field \"" + (field.length() > 40 ? field.substring(0, 40) : field) + "\"");
            }
        }
        for (String required : List.of("season", "matchday", "match")) {
            if (blank(texts.get(required))) problems.add("\"" + required + "\" is missing");
        }
        String reference = blank(texts.get("reference")) ? texts.get("sourceLink") : texts.get("reference");
        if (blank(reference)) {
            problems.add("Give a \"sourceLink\" or a \"reference\", so that a second import finds the incident again");
        } else if (!RecordedIncidentValues.isReference(reference.strip())) {
            problems.add("The reference must have at most " + RecordedIncidentValues.MAX_LINK + " plain characters without spaces");
        }
        return new Entry(texts.get("season"), texts.get("matchday"), texts.get("match"), number(node, "race"), number(node, "number"),
                texts.get("reportingTeam"), blank(reference) ? null : reference.strip(), values(texts, problems), problems);
    }

    private static Integer number(JsonNode node, String field) {
        var value = node.get(field);
        return value != null && value.isInt() && value.intValue() >= 1 && value.intValue() <= RecordedIncidentValues.MAX_NUMBER ? value.intValue() : null;
    }

    private static void list(String field, JsonNode value, Map<String, String> texts, List<String> problems) {
        if (value.isNull()) return;
        var items = new ArrayList<String>();
        value.forEach(item -> items.add(item.isTextual() ? item.textValue().strip() : null));
        if (!value.isArray() || items.contains(null)) problems.add("\"" + field + "\" must be a list of texts");
        else texts.put(field, String.join("\n", items));
    }

    private static RecordedIncidentValues values(Map<String, String> texts, List<String> problems) {
        LocalDate date = null;
        try {
            if (!blank(texts.get("decisionDate"))) date = LocalDate.parse(texts.get("decisionDate").strip());
        } catch (DateTimeException invalid) {
            problems.add("\"decisionDate\" must look like 2025-03-30");
        }
        try {
            return RecordedIncidentValues.of(texts.get("location"), texts.get("involvedDrivers"), texts.get("description"), texts.get("analysis"),
                    texts.get("decision"), date, texts.get("evidenceLinks"), texts.get("sourceLink"));
        } catch (RecordedIncidentException refused) {
            refused.getErrors().entrySet().stream().sorted(Map.Entry.comparingByKey())
                    .forEach(error -> problems.add("\"" + FILE_FIELDS.getOrDefault(error.getKey(), error.getKey()) + "\": " + error.getValue()));
            return null;
        }
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }
}
