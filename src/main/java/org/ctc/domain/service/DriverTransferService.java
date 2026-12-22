package org.ctc.domain.service;

import jakarta.persistence.EntityManager;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.ctc.domain.exception.EntityNotFoundException;
import org.ctc.domain.model.RaceLineup;
import org.ctc.domain.model.SeasonDriver;
import org.ctc.domain.model.Team;
import org.ctc.domain.repository.RaceLineupRepository;
import org.ctc.domain.repository.RaceRepository;
import org.ctc.domain.repository.RaceResultRepository;
import org.ctc.domain.repository.SeasonRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** Moves a season driver to another team; races he already scored in keep the old one. */
@Slf4j
@Service
@RequiredArgsConstructor
public class DriverTransferService {

    private final SeasonRepository seasons;
    private final RaceRepository races;
    private final RaceResultRepository results;
    private final RaceLineupRepository lineups;
    private final EntityManager entityManager;

    /**
     * Results without a lineup row take their team from the registration, so the move first stores the old
     * team as their lineup row. The caller's transaction must be READ_COMMITTED to see results saved while
     * it waited for the season lock.
     *
     * @return the number of scored races that received such a row
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public int transfer(SeasonDriver registration, Team team) {
        var seasonId = registration.getSeason().getId();
        try {
            seasons.findByIdForUpdate(seasonId).orElseThrow(() -> new EntityNotFoundException("Season", seasonId));
            races.findBySeasonForSelectionUpdate(seasonId);
        } catch (RuntimeException failure) {
            throw RaceSelectionConcurrency.translate(failure);
        }
        entityManager.refresh(registration);
        var previous = registration.getTeam();
        if (previous.getId().equals(team.getId())) {
            return 0;
        }
        var driver = registration.getDriver();
        int kept = 0;
        for (var result : results.findByDriverIdAndRaceMatchdayPhaseSeasonId(driver.getId(), seasonId)) {
            if (lineups.findByRaceIdAndDriverId(result.getRace().getId(), driver.getId()).isEmpty()) {
                lineups.save(new RaceLineup(result.getRace(), driver, previous));
                kept++;
            }
        }
        registration.setTeam(team);
        log.info("Moved driver {} from team {} to {} in season {}, {} scored races keep the old team",
                driver.getId(), previous.getId(), team.getId(), seasonId, kept);
        return kept;
    }
}
