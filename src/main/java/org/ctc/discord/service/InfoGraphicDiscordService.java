package org.ctc.discord.service;

import java.io.IOException;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.ctc.admin.service.InfoGraphicImageService;
import org.ctc.discord.DiscordWebhookClient;
import org.ctc.discord.dto.DiscordPostRef;
import org.ctc.discord.dto.NamedAttachment;
import org.ctc.discord.dto.WebhookPayload;
import org.ctc.discord.exception.DiscordApiException;
import org.ctc.discord.exception.DiscordApiExceptionMapper;
import org.ctc.discord.exception.DiscordNotFoundException;
import org.ctc.discord.exception.DiscordTransientException;
import org.ctc.discord.model.DiscordPost;
import org.ctc.discord.model.DiscordPostType;
import org.ctc.discord.repository.DiscordPostRepository;
import org.ctc.domain.exception.BusinessRuleException;
import org.ctc.domain.model.InfoGraphic;
import org.ctc.domain.service.InfoGraphicService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Posts each info graphic as its own message through the info graphics webhook and keeps that message current. */
@Slf4j
@Service
@RequiredArgsConstructor
public class InfoGraphicDiscordService {
    private static final String NO_WEBHOOK = "Configure the info graphics webhook in Discord Config first.";

    private final DiscordGlobalConfigService globalConfig;
    private final DiscordPostService posts;
    private final DiscordPostRepository postRepository;
    private final DiscordWebhookClient webhookClient;
    private final InfoGraphicImageService images;
    private final InfoGraphicService graphics;

    /** Why posting is not possible, or empty when it is. */
    public Optional<String> unavailableReason() {
        String url = globalConfig.getOrInitialize().getInfoGraphicsWebhookUrl();
        return url == null || url.isBlank() ? Optional.of(NO_WEBHOOK) : Optional.empty();
    }

    @Transactional(readOnly = true)
    public Set<UUID> postedIds(UUID seasonId) {
        return graphics.list(seasonId).stream()
                .map(InfoGraphic::getId)
                .filter(id -> !postRepository.findByPostTypeAndInfoGraphicId(DiscordPostType.INFO_GRAPHIC, id).isEmpty())
                .collect(Collectors.toSet());
    }

    /** Posts the graphic, or edits its earlier message; a message deleted in Discord is posted again. */
    @Transactional
    public DiscordPost post(UUID graphicId) throws DiscordApiException {
        return post(graphics.find(graphicId));
    }

    /** Posts or edits every graphic of the season in sort order and returns how many were sent. */
    @Transactional
    public int postAll(UUID seasonId) throws DiscordApiException {
        var all = graphics.list(seasonId);
        for (var graphic : all) post(graphic);
        return all.size();
    }

    /** Deletes the graphic's Discord messages; a message already gone counts as deleted. */
    @Transactional
    public void deleteMessages(UUID graphicId) throws DiscordApiException {
        String url = globalConfig.getOrInitialize().getInfoGraphicsWebhookUrl();
        for (var row : postRepository.findByPostTypeAndInfoGraphicId(DiscordPostType.INFO_GRAPHIC, graphicId)) {
            if (url != null && !url.isBlank() && posts.resolveAnnouncementChannelId(url).equals(row.getChannelId())) {
                try {
                    webhookClient.deleteMessage(url, row.getMessageId());
                } catch (DiscordNotFoundException alreadyGone) {
                    log.info("Info graphic message {} was already deleted in Discord", row.getMessageId());
                }
            }
            postRepository.delete(row);
        }
    }

    private DiscordPost post(InfoGraphic graphic) throws DiscordApiException {
        unavailableReason().ifPresent(reason -> { throw new BusinessRuleException(reason); });
        String url = globalConfig.getOrInitialize().getInfoGraphicsWebhookUrl();
        String channelId = posts.resolveAnnouncementChannelId(url);
        byte[] png;
        try {
            png = images.bytes(graphic);
        } catch (IOException e) {
            throw new DiscordTransientException(DiscordApiExceptionMapper.TRANSIENT_MESSAGE, e);
        }
        var attachments = List.of(new NamedAttachment(graphic.getSlug() + ".png", png));
        var ref = DiscordPostRef.infoGraphic(graphic);
        try {
            return posts.postOrEdit(channelId, url, DiscordPostType.INFO_GRAPHIC, WebhookPayload.empty(), attachments, ref);
        } catch (DiscordNotFoundException deleted) {
            var stale = postRepository.findByChannelIdAndPostTypeAndInfoGraphicId(channelId, DiscordPostType.INFO_GRAPHIC, graphic.getId());
            if (stale.isEmpty()) throw deleted;
            log.info("Info graphic message {} no longer exists; posting it again", stale.get().getMessageId());
            postRepository.delete(stale.get());
            postRepository.flush();
            return posts.postOrEdit(channelId, url, DiscordPostType.INFO_GRAPHIC, WebhookPayload.empty(), attachments, ref);
        }
    }
}
