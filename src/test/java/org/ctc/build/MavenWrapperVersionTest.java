package org.ctc.build;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class MavenWrapperVersionTest {

	@ParameterizedTest
	@ValueSource(strings = {"mvnw", "mvnw.cmd"})
	void givenWrapperProperties_whenReadingScript_thenScriptHasTheSameWrapperVersion(String script) throws IOException {
		// given
		var properties = new Properties();
		try (var reader = Files.newBufferedReader(Path.of(".mvn/wrapper/maven-wrapper.properties"))) {
			properties.load(reader);
		}

		// when
		var header = Files.readAllLines(Path.of(script)).stream()
				.filter(line -> line.contains("Apache Maven Wrapper startup batch script, version "))
				.findFirst().orElse("");

		// then
		assertThat(header)
				.as("%s was not regenerated, run ./mvnw org.apache.maven.plugins:maven-wrapper-plugin:%s:wrapper -Dtype=only-script",
						script, properties.getProperty("wrapperVersion"))
				.endsWith("version " + properties.getProperty("wrapperVersion"));
	}
}
