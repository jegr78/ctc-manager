package org.ctc.discord.web;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.SocketTimeoutException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.ctc.discord.exception.DiscordTransientException;
import org.ctc.domain.exception.BusinessRuleException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.web.servlet.mvc.support.RedirectAttributesModelMap;

@ExtendWith(OutputCaptureExtension.class)
class DiscordErrorFlashTest {

	@Test
	void givenDiscordFailureWithACause_whenAdded_thenMessageAndCategoryAreShownAndTheCauseIsLogged(CapturedOutput output) {
		// given
		var redirect = new RedirectAttributesModelMap();
		var failure = new DiscordTransientException("Discord did not answer", new SocketTimeoutException("read timed out"));

		// when
		DiscordErrorFlash.add(redirect, failure, "Post standings");

		// then
		assertThat(redirect.getFlashAttributes().get("errorMessage")).as("shown message").isEqualTo("Discord did not answer");
		assertThat(redirect.getFlashAttributes().get("errorCategory")).as("shown category").isEqualTo("transient");
		assertThat(output).as("log").contains("Post standings failed: category=transient", "cause=SocketTimeoutException");
	}

	@Test
	void givenRejectedAction_whenAdded_thenItsMessageIsShownAsIncompleteData() {
		// given
		var redirect = new RedirectAttributesModelMap();

		// when
		DiscordErrorFlash.add(redirect, new BusinessRuleException("Set a webhook first"), "Post standings");

		// then
		assertThat(redirect.getFlashAttributes().get("errorMessage")).as("shown message").isEqualTo("Set a webhook first");
		assertThat(redirect.getFlashAttributes().get("errorCategory")).as("shown category").isEqualTo("data-incomplete");
	}

	@Test
	void whenReadingTheControllers_thenNoneMapsDiscordCategoriesItself() throws Exception {
		// when
		List<Path> copies;
		try (var files = Files.walk(Path.of("src/main/java/org/ctc"))) {
			copies = files.filter(file -> file.toString().endsWith("Controller.java")).filter(file -> {
				try {
					return Files.readString(file).contains(".category().name()");
				} catch (java.io.IOException unreadable) {
					throw new java.io.UncheckedIOException(unreadable);
				}
			}).toList();
		}

		// then
		assertThat(copies).as("controllers with their own mapping").isEmpty();
	}
}
