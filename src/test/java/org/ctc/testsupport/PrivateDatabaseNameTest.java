package org.ctc.testsupport;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

class PrivateDatabaseNameTest {

	private static final Pattern DATASOURCE = Pattern.compile("(?:spring\\.datasource\\.url|DATABASE_URL)=jdbc:h2:mem:(\\w+(?:-\\w+)*)");
	private static final Pattern PARENT = Pattern.compile("class \\w+ extends (\\w+)");

	@Test
	void whenReadingAllTestClasses_thenEachPrivateDatabaseBelongsToOneOfThem() throws IOException {
		// when
		var sources = new TreeMap<String, String>();
		try (var files = Files.walk(Path.of("src/test/java"))) {
			for (var file : files.filter(path -> path.toString().endsWith(".java")).toList()) {
				sources.put(file.getFileName().toString().replace(".java", ""), Files.readString(file));
			}
		}
		var owners = new TreeMap<String, TreeSet<String>>();
		sources.forEach((type, source) -> {
			for (var name : databases(sources, type)) owners.computeIfAbsent(name, key -> new TreeSet<>()).add(type);
		});

		// then
		assertThat(owners).as("private databases found").isNotEmpty().doesNotContainKey("ctcdb");
		assertThat(owners.entrySet().stream().filter(entry -> entry.getValue().size() > 1).collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue)))
				.as("private databases that several test classes share").isEmpty();
	}

	/** The names in the class or, without one, those it inherits; a MariaDB class replaces the inherited URL by its container. */
	private static TreeSet<String> databases(Map<String, String> sources, String type) {
		var source = sources.getOrDefault(type, "");
		var names = DATASOURCE.matcher(source).results().map(match -> match.group(1)).collect(Collectors.toCollection(TreeSet::new));
		var parent = PARENT.matcher(source);
		if (names.isEmpty() && !type.contains("MariaDb") && parent.find()) return databases(sources, parent.group(1));
		return names;
	}
}
