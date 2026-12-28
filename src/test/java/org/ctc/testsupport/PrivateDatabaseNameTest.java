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

	private static final Pattern DATASOURCE = Pattern.compile("jdbc:h2:mem:(\\w+(?:-\\w+)*)(?=[;\"])");
	private static final Pattern OWN_UPLOADS = Pattern.compile("add\\(\"app\\.upload-dir\"|\"app\\.upload-dir=");
	private static final Pattern IMPORT = Pattern.compile("[iI]mport(?:Service|s)\\s*\\.execute\\(");
	private static final Pattern PARENT = Pattern.compile("class \\w+ extends (\\w+)");

	@Test
	void whenReadingAllTestClasses_thenEachPrivateDatabaseBelongsToOneOfThem() throws IOException {
		// when
		var sources = sources();
		var owners = new TreeMap<String, TreeSet<String>>();
		sources.forEach((type, source) -> {
			for (var name : databases(sources, type)) if (!name.equals("ctcdb")) owners.computeIfAbsent(name, key -> new TreeSet<>()).add(type);
		});

		// then
		assertThat(owners).as("private databases found").isNotEmpty();
		assertThat(owners.entrySet().stream().filter(entry -> entry.getValue().size() > 1).collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue)))
				.as("private databases that several test classes share").isEmpty();
	}

	@Test
	void whenReadingAllTestClasses_thenThoseWithTheirOwnUploadFolderHaveAPrivateDatabase() throws IOException {
		// when
		var sources = sources();
		var own = sources.entrySet().stream().filter(entry -> OWN_UPLOADS.matcher(entry.getValue()).find()).map(Map.Entry::getKey).toList();

		// then
		assertThat(own).as("classes with their own upload folder").isNotEmpty();
		assertThat(own.stream().filter(type -> !hasPrivateDatabase(sources, type)))
				.as("classes that seed the shared database, whose logo files other classes then miss").isEmpty();
	}

	@Test
	void whenReadingAllTestClasses_thenThoseThatImportIntoAPrivateDatabaseHaveTheirOwnUploadFolder() throws IOException {
		// when
		var sources = sources();
		var importing = sources.keySet().stream().filter(type -> matches(sources, type, IMPORT))
				.filter(type -> hasPrivateDatabase(sources, type)).toList();

		// then
		assertThat(importing).as("classes that import into a private database").isNotEmpty();
		assertThat(importing.stream().filter(type -> !matches(sources, type, OWN_UPLOADS)))
				.as("classes whose import replaces the shared upload folder by the files of their private database").isEmpty();
	}

	/** A MariaDB class has the one of its container. */
	private static boolean hasPrivateDatabase(Map<String, String> sources, String type) {
		return type.contains("MariaDb") || sources.get(type).contains("mariadb.getJdbcUrl()") || !databases(sources, type).isEmpty();
	}

	/** Whether the class or one it extends contains the pattern. */
	private static boolean matches(Map<String, String> sources, String type, Pattern pattern) {
		var source = sources.getOrDefault(type, "");
		return pattern.matcher(source).find() || PARENT.matcher(source).results().anyMatch(match -> matches(sources, match.group(1), pattern));
	}

	private static Map<String, String> sources() throws IOException {
		var sources = new TreeMap<String, String>();
		try (var files = Files.walk(Path.of("src/test/java"))) {
			for (var file : files.filter(path -> path.toString().endsWith(".java")).toList()) {
				sources.put(file.getFileName().toString().replace(".java", ""), Files.readString(file));
			}
		}
		return sources;
	}

	/** The names in the class or, without one, those it inherits; a MariaDB class replaces the inherited URL by its container. */
	private static TreeSet<String> databases(Map<String, String> sources, String type) {
		var source = sources.getOrDefault(type, "");
		var names = DATASOURCE.matcher(source).results().map(match -> match.group(1)).collect(Collectors.toCollection(TreeSet::new));
		if (names.isEmpty() && !type.contains("MariaDb")) {
			PARENT.matcher(source).results().forEach(match -> names.addAll(databases(sources, match.group(1))));
		}
		return names;
	}
}
