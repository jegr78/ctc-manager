package org.ctc.admin.service;

import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.ctc.admin.dto.InfoGraphicForm;
import org.ctc.admin.dto.InfoGraphicRow;
import org.ctc.discord.exception.DiscordApiException;
import org.ctc.discord.service.InfoGraphicDiscordService;
import org.ctc.domain.model.InfoGraphic;
import org.ctc.domain.model.InfoGraphicContent;
import org.ctc.domain.model.Season;
import org.ctc.domain.repository.SeasonRepository;
import org.ctc.domain.service.InfoGraphicDefaults;
import org.ctc.domain.service.InfoGraphicService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Prepares the info graphics pages and runs their actions; Discord messages are removed before a graphic is deleted. */
@Service
@RequiredArgsConstructor
public class InfoGraphicAdminService {
    private final InfoGraphicService graphics;
    private final InfoGraphicDiscordService discord;
    private final InfoGraphicImageService images;
    private final SeasonRepository seasons;

    public record Page(Season season, List<InfoGraphicRow> rows, List<DefaultSet> defaultSets,
                       List<Season> copySources, String discordUnavailableReason) {}

    public record DefaultSet(String name, String label) {}

    @Transactional(readOnly = true)
    public Optional<UUID> defaultSeasonId() {
        return seasons.findByActiveTrue().map(Season::getId)
                .or(() -> seasons.findAll().stream().max(Season.CHRONOLOGICAL).map(Season::getId));
    }

    @Transactional(readOnly = true)
    public Page page(UUID seasonId) {
        var season = seasons.findById(seasonId)
                .orElseThrow(() -> new org.ctc.domain.exception.EntityNotFoundException("Season", seasonId));
        var list = graphics.list(seasonId);
        var posted = discord.postedIds(seasonId);
        var rows = new java.util.ArrayList<InfoGraphicRow>();
        for (int i = 0; i < list.size(); i++) {
            var graphic = list.get(i);
            rows.add(new InfoGraphicRow(graphic.getId(), graphic.title(), graphic.getSlug(), graphic.bulletList().size(),
                    graphic.isShowInStream(), posted.contains(graphic.getId()), i == 0, i == list.size() - 1));
        }
        var sources = seasons.findAll().stream()
                .filter(other -> !other.getId().equals(seasonId))
                .sorted(Season.CHRONOLOGICAL.reversed())
                .toList();
        var sets = Arrays.stream(InfoGraphicDefaults.values()).map(set -> new DefaultSet(set.name(), set.label())).toList();
        return new Page(season, rows, sets, sources, discord.unavailableReason().orElse(null));
    }

    public InfoGraphicForm newForm(UUID seasonId) {
        var form = new InfoGraphicForm();
        form.setSeasonId(seasonId);
        return form;
    }

    @Transactional(readOnly = true)
    public InfoGraphicForm editForm(UUID id) {
        var graphic = graphics.find(id);
        var form = new InfoGraphicForm();
        form.setId(graphic.getId());
        form.setSeasonId(graphic.getSeason().getId());
        form.setTitleLine1(graphic.getTitleLine1());
        form.setTitleLine2(graphic.getTitleLine2());
        form.setFooter(graphic.getFooter());
        form.setBullets(graphic.getBullets());
        form.setShowInStream(graphic.isShowInStream());
        return form;
    }

    @Transactional(readOnly = true)
    public Season season(UUID seasonId) {
        return seasons.findById(seasonId)
                .orElseThrow(() -> new org.ctc.domain.exception.EntityNotFoundException("Season", seasonId));
    }

    /** Validates and stores the form; a {@link org.ctc.domain.exception.ValidationException} names the problem. */
    public InfoGraphic save(InfoGraphicForm form) {
        var content = content(form);
        return form.getId() == null
                ? graphics.create(form.getSeasonId(), content, form.isShowInStream())
                : graphics.update(form.getId(), content, form.isShowInStream());
    }

    public byte[] preview(InfoGraphicForm form) throws java.io.IOException {
        var content = content(form);
        InfoGraphicService.requireFits(content);
        return images.preview(season(form.getSeasonId()).getYear(), content);
    }

    @Transactional(readOnly = true)
    public Download download(UUID id) throws java.io.IOException {
        var graphic = graphics.find(id);
        return new Download(graphic.getSlug() + "-" + graphic.getSeason().getYear() + ".png", images.bytes(graphic));
    }

    public record Download(String filename, byte[] png) {}

    /** Removes the graphic's Discord messages first, so a failed Discord call leaves the graphic in place. */
    public UUID delete(UUID id) throws DiscordApiException {
        UUID seasonId = graphics.find(id).getSeason().getId();
        discord.deleteMessages(id);
        graphics.delete(id);
        return seasonId;
    }

    public UUID move(UUID id, boolean up) {
        graphics.move(id, up);
        return graphics.find(id).getSeason().getId();
    }

    public void createDefaults(UUID seasonId, String setName) {
        var set = Arrays.stream(InfoGraphicDefaults.values()).filter(value -> value.name().equals(setName)).findFirst()
                .orElseThrow(() -> new org.ctc.domain.exception.ValidationException("Choose a default set."));
        graphics.createDefaults(seasonId, set);
    }

    public void copyFrom(UUID seasonId, UUID sourceSeasonId) {
        graphics.copyFrom(seasonId, sourceSeasonId);
    }

    public void post(UUID id) throws DiscordApiException {
        discord.post(id);
    }

    /** Posts every graphic in sort order, each in its own transaction, so a failure keeps the messages already sent. */
    public int postAll(UUID seasonId) throws DiscordApiException {
        discord.unavailableReason().ifPresent(reason -> { throw new org.ctc.domain.exception.BusinessRuleException(reason); });
        var ids = graphics.list(seasonId).stream().map(InfoGraphic::getId).toList();
        for (var id : ids) discord.post(id);
        return ids.size();
    }

    private static InfoGraphicContent content(InfoGraphicForm form) {
        return InfoGraphicContent.of(form.getTitleLine1(), form.getTitleLine2(), form.getFooter(), form.getBullets());
    }
}
