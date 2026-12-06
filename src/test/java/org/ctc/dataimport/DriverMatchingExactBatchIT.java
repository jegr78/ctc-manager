package org.ctc.dataimport;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.ctc.TestHelper;
import org.ctc.domain.model.PsnAlias;
import org.ctc.domain.repository.PsnAliasRepository;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

@SpringBootTest
@ActiveProfiles("dev")
@Tag("integration")
@Transactional
class DriverMatchingExactBatchIT {

    @Autowired DriverMatchingService matching;
    @Autowired PsnAliasRepository aliases;
    @Autowired TestHelper helper;

    @Test
    void givenPsnIdsAndAliasesInTheDatabase_whenFindingExactDriversAtOnce_thenEveryNameMatchesAsItDoesAlone() {
        // given
        var exact = helper.createDriver("Test_DmBatch_Exact", "Exact");
        var aliased = helper.createDriver("Test_DmBatch_Aliased", "Aliased");
        aliases.save(new PsnAlias(aliased, "Test_DmBatch_OldName"));
        var names = List.of("Test_DmBatch_Exact", "TEST_DMBATCH_EXACT", "test_dmbatch_oldname", "Test_DmBatch_Nobody");

        // when
        var found = matching.findExactDrivers(names);

        // then
        assertThat(found).containsEntry("Test_DmBatch_Exact", exact).containsEntry("TEST_DMBATCH_EXACT", exact)
                .containsEntry("test_dmbatch_oldname", aliased).doesNotContainKey("Test_DmBatch_Nobody");
        for (var name : names) {
            assertThat(java.util.Optional.ofNullable(found.get(name))).as("%s matches as it does alone", name)
                    .isEqualTo(matching.findExactDriver(name));
        }
    }
}
