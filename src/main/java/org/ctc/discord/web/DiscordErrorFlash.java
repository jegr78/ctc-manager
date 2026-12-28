package org.ctc.discord.web;

import java.util.function.BiConsumer;
import lombok.extern.slf4j.Slf4j;
import org.ctc.discord.exception.DiscordApiException;
import org.ctc.domain.exception.BusinessRuleException;
import org.springframework.ui.Model;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

/** Shows a failed Discord action on the next page, or on the rendered one, and logs its category and cause. */
@Slf4j
public final class DiscordErrorFlash {

	private DiscordErrorFlash() {
	}

	public static void add(RedirectAttributes redirect, DiscordApiException failure, String action) {
		add(redirect::addFlashAttribute, failure, action);
	}

	public static void add(RedirectAttributes redirect, BusinessRuleException rejected, String action) {
		add(redirect::addFlashAttribute, rejected, action);
	}

	public static void show(Model model, DiscordApiException failure, String action) {
		add(model::addAttribute, failure, action);
	}

	public static void show(Model model, BusinessRuleException rejected, String action) {
		add(model::addAttribute, rejected, action);
	}

	private static void add(BiConsumer<String, Object> page, DiscordApiException failure, String action) {
		String category = failure.category().name().toLowerCase().replace('_', '-');
		Throwable cause = failure.getCause();
		log.warn("{} failed: category={}, exception={}, cause={}", action, category,
				failure.getClass().getSimpleName(), cause == null ? "none" : cause.getClass().getSimpleName());
		add(page, failure.getMessage(), category);
	}

	private static void add(BiConsumer<String, Object> page, BusinessRuleException rejected, String action) {
		log.warn("{} failed: category=data-incomplete, message={}", action, rejected.getMessage());
		add(page, rejected.getMessage(), "data-incomplete");
	}

	private static void add(BiConsumer<String, Object> page, String message, String category) {
		page.accept("errorMessage", message);
		page.accept("errorCategory", category);
	}
}
