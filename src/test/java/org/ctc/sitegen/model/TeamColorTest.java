package org.ctc.sitegen.model;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class TeamColorTest {

	private static final String CARD = "#171717";

	@Test
	void givenPrimaryTooDarkForTheCard_whenChoosing_thenTheNextTeamColorIsTaken() {
		// when / then
		assertThat(TeamColor.visible("#000000", "#ff0000", "#ffffff")).as("AHR").isEqualTo("#ff0000");
		assertThat(TeamColor.visible("#000000", "#1a1a1a", "#FFFFFF")).as("third color, lower case").isEqualTo("#ffffff");
		assertThat(TeamColor.visible("#016AFF", "#ffffff", null)).as("a visible primary color stays").isEqualTo("#016aff");
	}

	@Test
	void givenNoVisibleOrValidColor_whenChoosing_thenNeutralGrey() {
		// when / then
		assertThat(TeamColor.visible(null, null, null)).isEqualTo(TeamColor.NEUTRAL);
		assertThat(TeamColor.visible("#000000", "#101010", null)).isEqualTo(TeamColor.NEUTRAL);
		assertThat(TeamColor.visible("red", "#fff", "#ff0000;background:url(x)")).as("invalid stored values").isEqualTo(TeamColor.NEUTRAL);
	}

	@ParameterizedTest
	@ValueSource(strings = {"#ffffff", "#ffff04", "#ff0000", "#016aff", "#ff0808", "#9923e9", "#ec1818", "#8f8f8f", "#e68702", "#00ff00", TeamColor.NEUTRAL})
	void givenATeamColorBehindTheNames_whenMeasured_thenWinnerAndDimmedLoserKeepAaContrast(String color) throws IOException {
		// given
		var css = Files.readString(Path.of("src/main/resources/static/site/css/style.css"));
		double share = Integer.parseInt(match(css, "--team-tint: (\\d+)%")) / 100.0;

		// when
		var background = TeamColor.mix(color, CARD, share);

		// then
		assertThat(TeamColor.contrast(match(css, "--text: (#[0-9a-f]{6})"), background)).as("name on " + background).isGreaterThanOrEqualTo(4.5);
		assertThat(TeamColor.contrast(match(css, "--text-dim: (#[0-9a-f]{6})"), background)).as("dimmed name on " + background).isGreaterThanOrEqualTo(4.5);
		assertThat(TeamColor.contrast(match(css, "--text-dim: (#[0-9a-f]{6})"), TeamColor.mix(color, "#181818", share))).as("dimmed text of a team header").isGreaterThanOrEqualTo(4.5);
		assertThat(TeamColor.contrast(match(css, "--text: (#[0-9a-f]{6})"), TeamColor.mix(color, match(css, "--bg-hover: (#[0-9a-f]{6})"), share))).as("name in a hovered directory row").isGreaterThanOrEqualTo(4.5);
		assertThat(match(css, "--bg-card: (#[0-9a-f]{6})")).isEqualTo(CARD);
	}

	private static String match(String css, String pattern) {
		var matcher = Pattern.compile(pattern).matcher(css);
		assertThat(matcher.find()).as(pattern).isTrue();
		return matcher.group(1);
	}
}
