package org.ctc.domain.service;

import jakarta.persistence.PostRemove;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.ctc.domain.model.Matchday;
import org.ctc.domain.model.Race;
import org.ctc.domain.model.Season;
import org.ctc.domain.model.SeasonTeam;
import org.ctc.domain.model.TeamSignup;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

/**
 * Removes the upload folders of a deleted entity after the commit. As an entity listener it also sees rows that a
 * cascade deletes.
 */
@Component
@RequiredArgsConstructor
public class StoredFileCleanup {

    private final ObjectProvider<FileStorageService> storage;

    @PostRemove
    void removed(Object entity) {
        storage.ifAvailable(files -> folders(entity).forEach(files::deleteFolderAfterCommit));
    }

    private static List<String> folders(Object entity) {
        return switch (entity) {
            case Race race -> List.of("races/" + race.getId());
            case Matchday matchday -> List.of("trailers/matchday/" + matchday.getId(), "broadcast/matchdays/" + matchday.getId());
            case Season season -> List.of("broadcast/seasons/" + season.getId(), "team-cards/" + season.getId());
            case SeasonTeam team -> List.of("season-teams/" + team.getId());
            case TeamSignup signup -> List.of("signups/" + signup.getId());
            default -> List.of();
        };
    }
}
