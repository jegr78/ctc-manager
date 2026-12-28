package org.ctc.dataimport;

import java.util.List;
import java.util.UUID;
import org.ctc.TestHelper;
import org.ctc.domain.model.Driver;
import org.ctc.domain.repository.DriverRepository;
import org.ctc.domain.repository.TeamRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("dev")
@Transactional
class CsvImportControllerTest {

	@Autowired
	private MockMvc mockMvc;
	@Autowired
	private TestHelper testHelper;
	@Autowired
	private CsvImportService csvImportService;
	@Autowired
	private DriverRepository driverRepository;
	@Autowired
	private TeamRepository teamRepository;

	@Test
	void whenGetImportPage_thenShowsImportForm() throws Exception {
		// when / then
		mockMvc.perform(get("/admin/import"))
				.andExpect(status().isOk())
				.andExpect(view().name("admin/import"))
				.andExpect(model().attributeExists("seasons", "sheetsAvailable", "playoffMatchups"));
	}

	@Test
	void givenValidCsvFile_whenPreview_thenReturnsOk() throws Exception {
		// given
		var season = testHelper.createSeason("Import Preview Season");
		var matchday = testHelper.createMatchday(season, "Import MD1", 1);

		var csvContent = "Position,Driver,Team,Quali,Fastest Lap,Points\n1,TestDriver1,HOM,1,true,20\n2,TestDriver2,AWY,2,false,17";
		var file = new MockMultipartFile("file", "results.csv", "text/csv", csvContent.getBytes());

		// when / then
		mockMvc.perform(multipart("/admin/import/preview")
						.file(file)
						.param("seasonId", season.getId().toString())
						.param("matchdayLabel", matchday.getLabel())
						.param("matchdayId", matchday.getId().toString()))
				.andExpect(status().isOk());
	}

	@Test
	void givenMalformedCsvFile_whenPreview_thenHandlesErrorGracefully() throws Exception {
		// given
		// Use binary garbage that cannot be parsed as CSV with expected columns
		var file = new MockMultipartFile("file", "bad.csv", "text/csv",
				new byte[]{(byte) 0xFF, (byte) 0xFE, 0x00, 0x00});

		// when / then
		mockMvc.perform(multipart("/admin/import/preview")
						.file(file)
						.param("seasonId", UUID.randomUUID().toString())
						.param("matchdayLabel", "MD1"))
				.andExpect(status().isOk());
	}

	@Test
	void givenNoFile_whenExecute_thenRedirectsWithError() throws Exception {
		// when / then
		mockMvc.perform(post("/admin/import/execute")
						.param("seasonId", UUID.randomUUID().toString())
						.param("source", "csv"))
				.andExpect(status().is3xxRedirection())
				.andExpect(redirectedUrl("/admin/import"))
				.andExpect(flash().attributeExists("errorMessage"));
	}

	@Test
	void givenConflictingDecisionsForOnePsn_whenExecute_thenRejectWithoutImporting() throws Exception {
		// given
		var file = new MockMultipartFile("file", "card.csv", "text/csv",
				"Team,PSN ID,Position,Quali,FL\nTest_A,Test_conflict_psn,1,1,false\nTest_B,Test_other_psn,2,2,false\n".getBytes());

		// when / then
		mockMvc.perform(multipart("/admin/import/execute")
						.file(file)
						.param("seasonId", UUID.randomUUID().toString())
						.param("source", "csv")
						.param("confirm_Test_conflict_psn", "new")
						.param("confirm_Test_conflict_psn", UUID.randomUUID().toString()))
				.andExpect(status().is3xxRedirection())
				.andExpect(flash().attribute("errorMessage", org.hamcrest.Matchers.containsString(
						"Choose one assignment for Test_conflict_psn in every race")));
	}

	@Test
	void givenInvalidCsvFile_whenExecute_thenRedirectsWithError() throws Exception {
		// given
		var file = new MockMultipartFile("file", "bad.csv", "text/csv", "invalid,data".getBytes());

		// when / then
		mockMvc.perform(multipart("/admin/import/execute")
						.file(file)
						.param("seasonId", UUID.randomUUID().toString())
						.param("source", "csv"))
				.andExpect(status().is3xxRedirection())
				.andExpect(redirectedUrl("/admin/import"))
				.andExpect(flash().attributeExists("errorMessage"));
	}

	@Test
	void givenSheetsUnavailable_whenPreviewSheet_thenShowsErrorMessage() throws Exception {
		// when / then
		mockMvc.perform(post("/admin/import/preview-sheet")
						.param("sheetUrl", "https://docs.google.com/spreadsheets/d/abc123")
						.param("seasonId", UUID.randomUUID().toString())
						.param("matchdayLabel", "MD1"))
				.andExpect(status().isOk())
				.andExpect(view().name("admin/import"))
				.andExpect(model().attributeExists("errorMessage"));
	}


	@Test
	void givenValidCsvWithMatchedDrivers_whenExecute_thenRedirectsWithSuccess() throws Exception {
		// given
		var fixture = testHelper.createFullSeasonFixture("CsvExec");
		var season = fixture.season();
		var homeTeam = fixture.homeTeam();
		var awayTeam = fixture.awayTeam();

		// Create drivers that exist in DB (exact match)
		var driver1 = driverRepository.save(new Driver("csv_exec_drv1", "CsvExecDriver1"));
		var driver2 = driverRepository.save(new Driver("csv_exec_drv2", "CsvExecDriver2"));

		// CSV with correct format: Team, PSN ID, Position, Quali, FL
		var csvContent = homeTeam.getShortName() + ",csv_exec_drv1,1,1,true\n"
				+ awayTeam.getShortName() + ",csv_exec_drv2,2,2,false";
		var file = new MockMultipartFile("file", "results.csv", "text/csv", csvContent.getBytes());

		// Use a new matchday label so no duplicate
		// when / then
		mockMvc.perform(multipart("/admin/import/execute")
						.file(file)
						.param("seasonId", season.getId().toString())
						.param("matchdayLabel", "CsvExec ImportMD")
						.param("shownState", state(file, new CsvImportService.ImportMetadata(season.getId(), "CsvExec ImportMD", null, null)))
						.param("source", "csv"))
				.andExpect(status().is3xxRedirection())
				.andExpect(redirectedUrl("/admin/import"))
				.andExpect(flash().attributeExists("successMessage"));
	}


	@Test
	void givenValidCsvWithMatchedDrivers_whenPreview_thenShowsPreviewView() throws Exception {
		// given
		var fixture = testHelper.createFullSeasonFixture("CsvPrev");
		var season = fixture.season();
		var homeTeam = fixture.homeTeam();
		var awayTeam = fixture.awayTeam();

		var driver1 = driverRepository.save(new Driver("csv_prev_drv1", "CsvPrevDriver1"));
		var driver2 = driverRepository.save(new Driver("csv_prev_drv2", "CsvPrevDriver2"));

		var csvContent = homeTeam.getShortName() + ",csv_prev_drv1,1,1,true\n"
				+ awayTeam.getShortName() + ",csv_prev_drv2,2,2,false";
		var file = new MockMultipartFile("file", "results.csv", "text/csv", csvContent.getBytes());

		// when / then
		mockMvc.perform(multipart("/admin/import/preview")
						.file(file)
						.param("seasonId", season.getId().toString())
						.param("matchdayLabel", "CsvPrev ImportMD"))
				.andExpect(status().isOk())
				.andExpect(view().name("admin/import-preview"))
				.andExpect(model().attributeExists("preview", "metadata"))
				.andExpect(model().attribute("importBlocked", false));
	}

	@Test
	void givenCsvWithAMalformedRow_whenPreview_thenExecuteIsDisabledWithAHint() throws Exception {
		// given
		var fixture = testHelper.createFullSeasonFixture("CsvPrevBad");
		var csvContent = fixture.homeTeam().getShortName() + ",csv_prev_bad_drv1,1,1,true\n"
				+ fixture.awayTeam().getShortName() + ",csv_prev_bad_drv2,second,2,false";
		var file = new MockMultipartFile("file", "results.csv", "text/csv", csvContent.getBytes());

		// when / then
		mockMvc.perform(multipart("/admin/import/preview")
						.file(file)
						.param("seasonId", fixture.season().getId().toString())
						.param("matchdayLabel", "CsvPrevBad ImportMD"))
				.andExpect(status().isOk())
				.andExpect(model().attribute("importBlocked", true))
				.andExpect(content().string(org.hamcrest.Matchers.containsString(
						"An import with errors is rejected as a whole.")))
				.andExpect(content().string(org.hamcrest.Matchers.containsString(
						"<button type=\"submit\" autocomplete=\"off\" class=\"btn btn-primary\" disabled=\"disabled\">Execute Import</button>")));
	}


	@Test
	void givenExistingImportAndOverwriteEnabled_whenExecute_thenRedirectsToImport() throws Exception {
		// given
		var fixture = testHelper.createFullSeasonFixture("CsvOver");
		var season = fixture.season();
		var homeTeam = fixture.homeTeam();
		var awayTeam = fixture.awayTeam();
		var matchday = fixture.matchday();

		var driver1 = driverRepository.save(new Driver("csv_over_drv1", "CsvOverDriver1"));
		var driver2 = driverRepository.save(new Driver("csv_over_drv2", "CsvOverDriver2"));

		var csvContent = homeTeam.getShortName() + ",csv_over_drv1,1,1,true\n"
				+ awayTeam.getShortName() + ",csv_over_drv2,2,2,false";
		var file = new MockMultipartFile("file", "results.csv", "text/csv", csvContent.getBytes());

		// First import
		mockMvc.perform(multipart("/admin/import/execute")
						.file(file)
						.param("seasonId", season.getId().toString())
						.param("matchdayId", matchday.getId().toString())
						.param("shownState", state(file, new CsvImportService.ImportMetadata(season.getId(), null, null, null, null, matchday.getId())))
						.param("source", "csv"))
				.andExpect(status().is3xxRedirection());

		// when
		// Second import with overwrite=true
		var file2 = new MockMultipartFile("file", "results.csv", "text/csv", csvContent.getBytes());
		// then
		mockMvc.perform(multipart("/admin/import/execute")
						.file(file2)
						.param("seasonId", season.getId().toString())
						.param("matchdayId", matchday.getId().toString())
						.param("shownState", state(file2, new CsvImportService.ImportMetadata(season.getId(), null, null, null, null, matchday.getId())))
						.param("source", "csv")
						.param("overwrite", "true"))
				.andExpect(redirectedUrl("/admin/import"))
				.andExpect(flash().attributeExists("successMessage"));
	}

	private String state(MockMultipartFile file, CsvImportService.ImportMetadata metadata) throws Exception {
		return ImportCalls.state(csvImportService, List.of(csvImportService.parseAndPreview(file.getInputStream(), metadata)));
	}
}
