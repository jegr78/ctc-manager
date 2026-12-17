package org.ctc.admin.service;

import static org.assertj.core.api.Assertions.assertThat;

import org.ctc.admin.service.SocialGraphicService.SocialFormat;
import org.junit.jupiter.api.Test;

class SocialGraphicServiceTest {

	@Test
	void whenParsingFormats_thenOnlyLandscapeAndPortraitAreKnownInAnyCase() {
		// when / then
		assertThat(SocialFormat.parse("portrait")).contains(SocialFormat.PORTRAIT);
		assertThat(SocialFormat.parse("LANDSCAPE")).contains(SocialFormat.LANDSCAPE);
		assertThat(SocialFormat.parse("square")).isEmpty();
		assertThat(SocialFormat.parse(null)).isEmpty();
		assertThat(SocialFormat.PORTRAIT.fileSuffix()).isEqualTo("-4x5");
	}
}
