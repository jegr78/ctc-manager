package org.ctc.domain.service;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.ctc.domain.exception.CommunityLinkException;
import org.ctc.domain.exception.EntityNotFoundException;
import org.ctc.domain.model.CommunityLink;
import org.ctc.domain.model.CommunityLinkValues;
import org.ctc.domain.repository.CommunityLinkRepository;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Maintains the community links of the website; every write locks the list, so order and addresses stay consistent. */
@Slf4j
@Service
@RequiredArgsConstructor
public class CommunityLinkService {

    public enum Direction { UP, DOWN }

    /** Where a link stands, counted from 1; {@code current} is false when it was elsewhere than the request said, so nothing changed. */
    public record Position(String name, int number, int total, boolean current) {
    }

    private final CommunityLinkRepository repository;

    @Transactional(readOnly = true)
    public List<CommunityLink> list() {
        return repository.findAllByOrderBySortIndexAscIdAsc();
    }

    @Transactional(readOnly = true)
    public CommunityLink find(UUID id) {
        return repository.findById(id).orElseThrow(() -> new EntityNotFoundException("CommunityLink", id));
    }

    /** Appends a new link when {@code id} is null, else changes the stored one and keeps its place. */
    @Transactional
    public CommunityLink save(UUID id, String name, String url) {
        var values = CommunityLinkValues.of(name, url);
        var links = repository.findAllForUpdate();
        var link = id == null ? new CommunityLink() : find(links, id);
        String key = CommunityLinkValues.key(values.url());
        links.stream().filter(other -> other != link && CommunityLinkValues.key(other.getUrl()).equals(key)).findFirst()
                .ifPresent(other -> { throw duplicate("\"" + other.getName() + "\" already has this address."); });
        number(links);
        if (id == null) link.setSortIndex(links.size());
        link.setName(values.name());
        link.setUrl(values.url());
        CommunityLink saved;
        try {
            saved = repository.saveAndFlush(link);
        } catch (DataIntegrityViolationException storedMeanwhile) {
            throw duplicate("Another link already has this address.");
        }
        log.info("Saved community link {}", saved.getId());
        return saved;
    }

    /** Swaps the link with its neighbour above ({@code UP}) or below; at either end nothing changes. {@code shown} is its number on the page. */
    @Transactional
    public Position move(UUID id, Direction direction, int shown) {
        var links = repository.findAllForUpdate();
        var link = find(links, id);
        int index = links.indexOf(link);
        if (index + 1 != shown) return new Position(link.getName(), index + 1, links.size(), false);
        int target = Math.clamp(direction == Direction.UP ? index - 1 : index + 1, 0, links.size() - 1);
        links.add(target, links.remove(index));
        number(links);
        repository.saveAll(links);
        log.info("Moved community link {} to position {}", id, target + 1);
        return new Position(link.getName(), target + 1, links.size(), true);
    }

    @Transactional
    public void delete(UUID id) {
        repository.delete(find(repository.findAllForUpdate(), id));
        log.info("Deleted community link {}", id);
    }

    private static void number(List<CommunityLink> links) {
        for (int i = 0; i < links.size(); i++) links.get(i).setSortIndex(i);
    }

    private static CommunityLink find(List<CommunityLink> links, UUID id) {
        return links.stream().filter(link -> link.getId().equals(id)).findFirst()
                .orElseThrow(() -> new EntityNotFoundException("CommunityLink", id));
    }

    private static CommunityLinkException duplicate(String message) {
        return new CommunityLinkException(Map.of("url", message));
    }
}
