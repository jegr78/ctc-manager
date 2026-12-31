package org.ctc.discord.web;

import static org.springframework.util.StringUtils.hasText;

import jakarta.validation.Valid;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import lombok.RequiredArgsConstructor;
import org.ctc.discord.DiscordBotIdentityCache;
import org.ctc.discord.DiscordEmojiCache;
import org.ctc.discord.DiscordRestClient;
import org.ctc.discord.DiscordRestClient.BotUser;
import org.ctc.discord.DiscordRoleCache;
import org.ctc.discord.DiscordWebhookClient;
import org.ctc.discord.dto.DiscordConfigForm;
import org.ctc.discord.dto.WebhookPayload;
import org.ctc.discord.exception.DiscordApiException;
import org.ctc.discord.model.DiscordGlobalConfig;
import org.ctc.discord.model.DiscordWebhookTarget;
import org.ctc.discord.service.DiscordGlobalConfigService;
import org.ctc.discord.service.DiscordWebhookCreationService;
import org.ctc.domain.exception.BusinessRuleException;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.validation.BindingResult;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

@Controller
@RequestMapping("/admin/discord-config")
@RequiredArgsConstructor
public class DiscordConfigController {

	private static final String REDIRECT = "redirect:/admin/discord-config";
	private static final String VIEW = "admin/discord-config";

	private final DiscordBotIdentityCache botIdentityCache;
	private final DiscordEmojiCache emojiCache;
	private final DiscordGlobalConfigService configService;
	private final DiscordRestClient discordRestClient;
	private final DiscordRoleCache roleCache;
	private final DiscordWebhookClient webhookClient;
	private final DiscordWebhookCreationService webhookCreation;

	@GetMapping
	public String view(Model model) {
		DiscordGlobalConfig current = configService.getOrInitialize();
		model.addAttribute("config", current);
		if (!model.containsAttribute("form")) {
			var form = toForm(current);
			form.setAnnouncementChannelId(flashed(model, "announcementChannelId"));
			form.setInfoGraphicsChannelId(flashed(model, "infoGraphicsChannelId"));
			model.addAttribute("form", form);
		}
		return VIEW;
	}

	@PostMapping("/save")
	public String save(
			@Valid @ModelAttribute("form") DiscordConfigForm form,
			BindingResult bindingResult,
			Model model,
			RedirectAttributes redirectAttributes) {
		if (bindingResult.hasErrors()) {
			return renderAgain(model);
		}
		Set<DiscordWebhookTarget> kept;
		try {
			kept = configService.save(form);
		} catch (BusinessRuleException e) {
			DiscordErrorFlash.show(model, e, "Save Configuration");
			return renderAgain(model);
		}
		redirectAttributes.addFlashAttribute("successMessage", "Configuration saved."
				+ (kept.isEmpty() ? "" : " Changed by somebody else since this page was opened, and left as stored: " + labels(kept) + "."));
		keepUnusedChannelIds(form, redirectAttributes);
		return REDIRECT;
	}

	private static void keepUnusedChannelIds(DiscordConfigForm form, RedirectAttributes redirectAttributes) {
		var unused = Stream.of(DiscordWebhookTarget.ANNOUNCEMENT, DiscordWebhookTarget.INFO_GRAPHICS)
				.filter(target -> hasText(form.channelId(target))).toList();
		if (unused.isEmpty()) {
			return;
		}
		redirectAttributes.addFlashAttribute("announcementChannelId", form.getAnnouncementChannelId());
		redirectAttributes.addFlashAttribute("infoGraphicsChannelId", form.getInfoGraphicsChannelId());
		redirectAttributes.addFlashAttribute("warningMessage", "No webhook was created for: " + labels(unused)
				+ ". What you typed is still on this page. Choose \"Create webhook\" to use it.");
	}

	private static String labels(Collection<DiscordWebhookTarget> targets) {
		return targets.stream().map(DiscordWebhookTarget::getLabel).collect(Collectors.joining(", "));
	}

	/** Answers a POST with the page itself, which a browser reload would submit again. */
	private String renderAgain(Model model) {
		model.addAttribute("config", configService.getOrInitialize());
		model.addAttribute("answersPost", true);
		return VIEW;
	}

	/** Renders the page itself instead of redirecting, so that unsaved input in the other fields stays. */
	@PostMapping("/create-webhook")
	public String createWebhook(
			@RequestParam DiscordWebhookTarget target,
			@RequestParam(defaultValue = "") Set<DiscordWebhookTarget> replace,
			@ModelAttribute("form") DiscordConfigForm form,
			Model model) {
		try {
			var outcome = webhookCreation.create(target, form, replace.contains(target));
			model.addAttribute("successMessage", switch (outcome) {
				case CREATED -> "The " + target.getLabel() + " webhook was created and stored.";
				case REUSED -> "The bot's existing webhook of this channel was stored as " + target.getLabel() + " webhook.";
				case UNCHANGED -> "The " + target.getLabel() + " webhook is already the bot's webhook of this channel.";
			} + " Other changes on this page are only stored when you choose Save.");
		} catch (DiscordApiException e) {
			DiscordErrorFlash.show(model, e, "Create Webhook");
		} catch (BusinessRuleException e) {
			DiscordErrorFlash.show(model, e, "Create Webhook");
		}
		return renderAgain(model);
	}

	@PostMapping("/test-connection")
	public String testConnection(RedirectAttributes redirectAttributes) {
		try {
			BotUser user = discordRestClient.fetchBotUser();
			redirectAttributes.addFlashAttribute("successMessage", "Connected as " + user.username());
		} catch (DiscordApiException e) {
			DiscordErrorFlash.add(redirectAttributes, e, "Test Connection");
		}
		return REDIRECT;
	}

	@PostMapping("/test-webhook")
	public String testWebhook(RedirectAttributes redirectAttributes) {
		DiscordGlobalConfig current = configService.getOrInitialize();
		String webhookUrl = current.getAnnouncementWebhookUrl();
		if (!hasText(webhookUrl)) {
			redirectAttributes.addFlashAttribute("errorMessage", "Announcement webhook URL is not configured.");
			redirectAttributes.addFlashAttribute("errorCategory", "not-found");
			return REDIRECT;
		}
		try {
			webhookClient.execute(webhookUrl, new WebhookPayload("Test from CTC-Manager", List.of()));
			redirectAttributes.addFlashAttribute("successMessage", "Webhook test message delivered.");
		} catch (DiscordApiException e) {
			DiscordErrorFlash.add(redirectAttributes, e, "Test Announcement Webhook");
		}
		return REDIRECT;
	}

	@PostMapping("/refresh-roles-cache")
	public String refreshRolesCache(RedirectAttributes redirectAttributes) {
		DiscordGlobalConfig current = configService.getOrInitialize();
		String guildId = current.getGuildId();
		if (!hasText(guildId)) {
			redirectAttributes.addFlashAttribute("errorMessage", "Guild ID is not configured.");
			redirectAttributes.addFlashAttribute("errorCategory", "not-found");
			return REDIRECT;
		}
		try {
			List<org.ctc.discord.dto.Role> roles = discordRestClient.fetchGuildRoles(guildId);
			int count = roleCache.refresh(roles);
			botIdentityCache.refresh();
			redirectAttributes.addFlashAttribute(
					"successMessage", "Server roles refreshed (" + count + " entries).");
		} catch (DiscordApiException e) {
			DiscordErrorFlash.add(redirectAttributes, e, "Refresh Server Roles");
		}
		return REDIRECT;
	}

	@PostMapping("/refresh-emoji-cache")
	public String refreshEmojiCache(RedirectAttributes redirectAttributes) {
		DiscordGlobalConfig current = configService.getOrInitialize();
		String guildId = current.getGuildId();
		if (!hasText(guildId)) {
			redirectAttributes.addFlashAttribute("errorMessage", "Guild ID is not configured.");
			redirectAttributes.addFlashAttribute("errorCategory", "not-found");
			return REDIRECT;
		}
		try {
			Map<String, String> emojis = discordRestClient.fetchGuildEmojis(guildId);
			int refreshed = emojiCache.refresh(emojis);
			redirectAttributes.addFlashAttribute(
					"successMessage", "Emoji cache refreshed (" + refreshed + " entries).");
		} catch (DiscordApiException e) {
			DiscordErrorFlash.add(redirectAttributes, e, "Refresh Emoji Cache");
		}
		return REDIRECT;
	}

	private static DiscordConfigForm toForm(DiscordGlobalConfig config) {
		DiscordConfigForm form = new DiscordConfigForm();
		form.setGuildId(nullSafe(config.getGuildId()));
		for (DiscordWebhookTarget target : DiscordWebhookTarget.values()) {
			form.showWebhook(target, target.webhookUrl(config));
		}
		form.setRaceResultsForumChannelId(nullSafe(config.getRaceResultsForumChannelId()));
		form.setStandingsForumChannelId(nullSafe(config.getStandingsForumChannelId()));
		form.setVsEmojiName(nullSafe(config.getVsEmojiName()));
		form.setBotApplicationId(config.getBotApplicationId());
		form.setCurrentMatchCategoryId(nullSafe(config.getCurrentMatchCategoryId()));
		form.setMatchdayPairingsTemplate(nullSafe(config.getMatchdayPairingsTemplate()));
		form.setStewardsChannelId(nullSafe(config.getStewardsChannelId()));
		form.setIncidentStaffRoleIds(nullSafe(config.getIncidentStaffRoleIds()));
		form.setStewardsForumTagIds(nullSafe(config.getStewardsForumTagIds()));
		form.setSignupChannelId(nullSafe(config.getSignupChannelId()));
		form.setTeamManagerRoleId(nullSafe(config.getTeamManagerRoleId()));
		return form;
	}

	private static String flashed(Model model, String name) {
		return model.getAttribute(name) instanceof String value ? value : "";
	}

	private static String nullSafe(String value) {
		return value == null ? "" : value;
	}
}
