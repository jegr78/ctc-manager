package org.ctc.admin.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.view;

import java.util.UUID;
import org.ctc.TestHelper;
import org.ctc.domain.model.SiteSlug;
import org.ctc.domain.model.SiteSlugKind;
import org.ctc.domain.repository.SiteSlugRepository;
import org.jsoup.Jsoup;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("dev")
@Tag("integration")
@Transactional
class DataAuditControllerIT {

	@Autowired private MockMvc mockMvc;
	@Autowired private SiteSlugRepository siteSlugRepository;
	@Autowired private TestHelper testHelper;
    @Autowired private org.ctc.domain.repository.CarRepository cars;

    @Test
    void givenMarkupInACarName_whenReadingAudit_thenTheFindingIsEscaped() throws Exception {
        // given
        var car = new org.ctc.domain.model.Car("Test <img src=x onerror='window.injected=1'>", "Unreviewed year " + UUID.randomUUID());
        car.setCategory(org.ctc.domain.model.CarCategory.GR_3);
        car.setDrivetrain(org.ctc.domain.model.Drivetrain.MR);
        car.setModelYear(2016);
        cars.saveAndFlush(car);
        // when
        var response = mockMvc.perform(get("/admin/data-audit")).andExpect(status().isOk()).andReturn();
        // then
        var page = Jsoup.parse(response.getResponse().getContentAsString());
        var row = page.select("#audit-car_metadata tbody tr").stream()
                .filter(element -> element.text().contains(car.getId().toString())).findFirst().orElseThrow();
        assertThat(row.text()).contains(car.getDisplayName(), "missing review provenance");
        assertThat(page.select("img[src=x], [onerror]")).isEmpty();
    }

	@Test
	void givenSharedTeamSlugOfAnOlderVersion_whenAuditPageShown_thenItIsNotReported() throws Exception {
		// given
		String slug = "test-audit-page-" + UUID.randomUUID().toString().substring(0, 8);
		siteSlugRepository.save(new SiteSlug(SiteSlugKind.TEAM, slug, slug, null));

		// when
		var result = mockMvc.perform(get("/admin/data-audit"))
				.andExpect(status().isOk())
				.andExpect(view().name("admin/data-audit"))
				.andExpect(content().string(not(containsString(slug))))
				.andReturn();

		// then
		var page = Jsoup.parse(result.getResponse().getContentAsString());
		assertThat(page.select("#sidebar a.active[href='/admin/data-audit'][aria-current='page']")).hasSize(1);
	}
}
