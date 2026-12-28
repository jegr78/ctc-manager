package org.ctc.domain.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import org.ctc.domain.model.Team;
import org.ctc.domain.repository.TeamRepository;
import org.ctc.testsupport.TestImages;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.ActiveProfiles;

/** Commits its data, because a replaced logo file is only deleted after the commit. */
@SpringBootTest
@ActiveProfiles("dev")
@Tag("integration")
class TeamLogoUploadIT {

	private static final byte[] PNG = TestImages.png(64, 48);

	@Autowired
	TeamManagementService service;

	@Autowired
	TeamRepository teams;

	@Autowired
	FileStorageService storage;

	private final List<UUID> created = new ArrayList<>();

	@AfterEach
	void removeTeams() {
		Collections.reverse(created);
		created.forEach(id -> {
			storage.delete(logoOf(id));
			teams.deleteById(id);
		});
	}

	@Test
	void givenSubTeamsInheritedTheLogo_whenTheParentGetsANewOne_thenTheyFollowAndTheOldFileIsGone() {
		// given
		UUID parent = team(null);
		UUID inheriting = team(parent);
		UUID own = team(parent);
		service.uploadLogo(own, logo("own.png"));
		service.uploadLogo(parent, logo("first.png"));
		String first = logoOf(parent);
		String ownLogo = logoOf(own);
		assertThat(logoOf(inheriting)).as("inherited logo").isEqualTo(first);

		// when
		service.uploadLogo(parent, logo("second.png"));

		// then
		assertThat(logoOf(parent)).as("new parent logo").isNotEqualTo(first);
		assertThat(logoOf(inheriting)).as("the inheriting sub-team follows").isEqualTo(logoOf(parent));
		assertThat(logoOf(own)).as("an own logo stays").isEqualTo(ownLogo);
		assertThat(storage.exists(logoOf(parent))).as("new file").isTrue();
		assertThat(storage.exists(first)).as("the unused old file").isFalse();
	}

	@Test
	void givenSharedLogo_whenASubTeamGetsItsOwn_thenTheOthersKeepTheSharedFile() {
		// given
		UUID parent = team(null);
		UUID first = team(parent);
		UUID second = team(parent);
		service.uploadLogo(parent, logo("shared.png"));
		String shared = logoOf(parent);

		// when
		service.uploadLogo(first, logo("own.png"));

		// then
		assertThat(logoOf(first)).as("own logo").isNotEqualTo(shared);
		assertThat(List.of(logoOf(parent), logoOf(second))).as("parent and sister team").containsOnly(shared);
		assertThat(storage.exists(shared)).as("the shared file is still there").isTrue();
	}

	private UUID team(UUID parentId) {
		String suffix = UUID.randomUUID().toString().substring(0, 6);
		var team = new Team("T-Logo-" + suffix, "tl" + suffix);
		if (parentId != null) {
			team.setParentTeam(teams.findById(parentId).orElseThrow());
		}
		UUID id = teams.save(team).getId();
		created.add(id);
		return id;
	}

	private String logoOf(UUID id) {
		return teams.findById(id).orElseThrow().getLogoUrl();
	}

	private static MockMultipartFile logo(String name) {
		return new MockMultipartFile("logo", name, "image/png", PNG);
	}
}
