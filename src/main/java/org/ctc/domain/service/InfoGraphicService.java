package org.ctc.domain.service;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.ctc.domain.exception.EntityNotFoundException;
import org.ctc.domain.exception.ValidationException;
import org.ctc.domain.model.InfoGraphic;
import org.ctc.domain.model.InfoGraphicContent;
import org.ctc.domain.model.Season;
import org.ctc.domain.repository.InfoGraphicRepository;
import org.ctc.domain.repository.SeasonRepository;
import org.ctc.util.LogSanitizer;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Stores the info graphics of a season; writes lock the owning season so slugs and sort order stay unique. */
@Slf4j
@Service
@RequiredArgsConstructor
public class InfoGraphicService {
    private final InfoGraphicRepository repository;
    private final SeasonRepository seasons;
    private final ApplicationEventPublisher events;

    @Transactional(readOnly = true)
    public List<InfoGraphic> list(UUID seasonId) {
        return repository.findBySeasonIdOrderBySortIndexAscIdAsc(seasonId);
    }

    @Transactional(readOnly = true)
    public InfoGraphic find(UUID id) {
        return repository.findById(id).orElseThrow(() -> new EntityNotFoundException("InfoGraphic", id));
    }

    /** Fails with a {@link ValidationException} when the bullets do not fit at the minimum font size. */
    public static void requireFits(InfoGraphicContent content) {
        InfoGraphicLayout.fontSize(content.bullets());
    }

    @Transactional
    public InfoGraphic create(UUID seasonId, InfoGraphicContent content, boolean showInStream) {
        requireFits(content);
        var season = lock(seasonId);
        var existing = list(seasonId);
        var created = append(season, existing, content, showInStream);
        log.info("Created info graphic {} in season {}", LogSanitizer.sanitize(created.title()), seasonId);
        return created;
    }

    @Transactional
    public InfoGraphic update(UUID id, InfoGraphicContent content, boolean showInStream) {
        requireFits(content);
        var graphic = find(id);
        lock(graphic.getSeason().getId());
        graphic.apply(content);
        graphic.setShowInStream(showInStream);
        var saved = repository.save(graphic);
        log.info("Updated info graphic {}", id);
        return saved;
    }

    @Transactional
    public void delete(UUID id) {
        var graphic = find(id);
        UUID seasonId = graphic.getSeason().getId();
        lock(seasonId);
        repository.delete(graphic);
        events.publishEvent(new InfoGraphicDeletedEvent(id));
        log.info("Deleted info graphic {}", id);
    }

    /** Swaps the graphic with its neighbour above ({@code up}) or below; at either end nothing changes. */
    @Transactional
    public void move(UUID id, boolean up) {
        var graphic = find(id);
        lock(graphic.getSeason().getId());
        var ordered = list(graphic.getSeason().getId());
        int index = ordered.indexOf(graphic);
        int target = up ? index - 1 : index + 1;
        if (index < 0 || target < 0 || target >= ordered.size()) return;
        var neighbour = ordered.get(target);
        for (int i = 0; i < ordered.size(); i++) ordered.get(i).setSortIndex(i);
        graphic.setSortIndex(target);
        neighbour.setSortIndex(index);
        repository.saveAll(ordered);
    }

    /** Appends the set after the season's graphics and returns the new ones. */
    @Transactional
    public List<InfoGraphic> createDefaults(UUID seasonId, InfoGraphicDefaults set) {
        var season = lock(seasonId);
        var existing = new ArrayList<>(list(seasonId));
        var created = new ArrayList<InfoGraphic>();
        for (var graphic : set.graphics()) {
            created.add(append(season, existing, graphic.content(), graphic.showInStream()));
            existing.add(created.getLast());
        }
        log.info("Added default info graphics {} to season {}", set, seasonId);
        return created;
    }

    @Transactional
    public List<InfoGraphic> copyFrom(UUID targetSeasonId, UUID sourceSeasonId) {
        if (targetSeasonId.equals(sourceSeasonId)) throw new ValidationException("Choose a different season to copy from.");
        var season = lock(targetSeasonId);
        seasons.findById(sourceSeasonId).orElseThrow(() -> new EntityNotFoundException("Season", sourceSeasonId));
        var existing = new ArrayList<>(list(targetSeasonId));
        var created = new ArrayList<InfoGraphic>();
        for (var source : list(sourceSeasonId)) {
            created.add(append(season, existing, source.content(), source.isShowInStream()));
            existing.add(created.getLast());
        }
        log.info("Copied info graphics of season {} to season {}", sourceSeasonId, targetSeasonId);
        return created;
    }

    private InfoGraphic append(Season season, List<InfoGraphic> existing, InfoGraphicContent content, boolean showInStream) {
        var taken = existing.stream().map(InfoGraphic::getSlug).collect(Collectors.toCollection(HashSet::new));
        var graphic = new InfoGraphic();
        graphic.setSeason(season);
        graphic.apply(content);
        graphic.setShowInStream(showInStream);
        graphic.setSlug(InfoGraphicContent.uniqueSlug(InfoGraphicContent.slugBase(content.titleLine1(), content.titleLine2()), taken));
        graphic.setSortIndex(existing.stream().mapToInt(InfoGraphic::getSortIndex).max().orElse(-1) + 1);
        return repository.save(graphic);
    }

    private Season lock(UUID seasonId) {
        return seasons.findByIdForUpdate(seasonId).orElseThrow(() -> new EntityNotFoundException("Season", seasonId));
    }
}
