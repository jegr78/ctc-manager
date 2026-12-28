package org.ctc.e2e;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.time.Instant;
import java.util.Arrays;
import java.util.UUID;
import org.ctc.TestHelper;
import org.ctc.domain.model.Season;
import org.ctc.domain.model.SignupWindow;
import org.ctc.domain.repository.SeasonRepository;
import org.ctc.domain.repository.TeamSignupRepository;
import org.ctc.domain.service.FileStorageService;
import org.ctc.domain.service.ImageContent;
import org.ctc.domain.service.SeasonManagementService;
import org.ctc.testsupport.TestAvif;
import org.ctc.testsupport.TestImages;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.client.RestClient;

/** Sends logos through the public request and the real converter. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = "ctc.signup.max-per-hour=50")
@ActiveProfiles("dev")
@Tag("e2e")
class SignupLogoE2ETest {

    @LocalServerPort int port;
    @Autowired SeasonManagementService seasonService;
    @Autowired SeasonRepository seasons;
    @Autowired TeamSignupRepository signups;
    @Autowired FileStorageService files;
    @Autowired TransactionTemplate tx;
    @Autowired TestHelper helper;
    private final String suffix = UUID.randomUUID().toString().substring(0, 5);
    private Season season;

    private record Answer(int status, String body) { }

    @BeforeEach
    void openSeason() {
        season = seasonService.save(null, "Test Signup Logo " + suffix, 2093, 1, "", false);
        seasonService.save(season.getId(), season.getName(), 2093, 1, "", false, null, null, null, null, null,
                new SignupWindow(true, Instant.parse("2093-01-31T20:00:00Z")));
    }

    @AfterEach
    void removeSeason() {
        tx.executeWithoutResult(status -> {
            signups.deleteAll(signups.findBySeasonId(season.getId()));
            signups.flush();
            seasons.findById(season.getId()).ifPresent(helper::deleteSeasonCascade);
        });
    }

    @Test
    void givenLogosOfEveryFormat_whenSigningUp_thenEachIsStoredAsANewPng() throws Exception {
        // given
        byte[][] logos = {TestImages.fixture("opaque.webp"), TestImages.fixture("avif/libaom-10bit-422.avif"), TestImages.fixture("avif/apple-alpha.avif"),
                TestImages.fixture("avif/libaom-grid.avif")};

        // when
        for (int i = 0; i < logos.length; i++) assertThat(submit("Test Logo " + i + suffix, i + suffix, logos[i]).status()).isEqualTo(201);

        // then
        assertThat(signups.findBySeasonId(season.getId())).hasSize(logos.length).allSatisfy(signup ->
                assertThat(ImageContent.detect(Files.readAllBytes(files.resolve(signup.getLogoUrl())))).isEqualTo(ImageContent.Format.PNG));
    }

    @Test
    void givenDisguisedOrDamagedLogo_whenSigningUp_thenTheLogoIsNamedAndNothingIsStored() {
        // given
        byte[] disguised = TestAvif.with(TestAvif.picture(64, 48, 16_000, 16_000)).build();
        byte[] webp = TestImages.fixture("opaque.webp");

        // when
        var larger = submit("Test Large " + suffix, "L" + suffix, disguised);
        var compact = submit("Test Mini " + suffix, "M" + suffix, TestImages.fixture("avif/unsupported-mini.avif"));
        var damaged = submit("Test Damaged " + suffix, "D" + suffix, Arrays.copyOf(webp, webp.length / 2));

        // then
        assertThat(larger).isEqualTo(new Answer(400, "{\"field\":\"logo\",\"message\":\"The AVIF image holds a picture of another size than it states\"}"));
        assertThat(compact.body()).contains("\"field\":\"logo\"", "plain AVIF");
        assertThat(damaged.body()).contains("\"field\":\"logo\"", "damaged");
        assertThat(signups.findBySeasonId(season.getId())).isEmpty();
    }

    private Answer submit(String name, String shortName, byte[] logo) {
        String json = """
                {"name":"%s","shortName":"%s","people":[{"role":"MANAGER","name":"Test Manager","discordName":"test"},{"role":"STEWARD","name":"Test Steward"}]}"""
                .formatted(name, shortName);
        byte[] body = TestImages.concat(("--x\r\nContent-Disposition: form-data; name=\"signup\"; filename=\"blob\"\r\nContent-Type: application/json\r\n\r\n" + json
                        + "\r\n--x\r\nContent-Disposition: form-data; name=\"logo\"; filename=\"logo\"\r\nContent-Type: application/octet-stream\r\n\r\n").getBytes(UTF_8),
                logo, "\r\n--x--\r\n".getBytes(UTF_8));
        return RestClient.create().post().uri("http://127.0.0.1:" + port + "/signup").header("Content-Type", "multipart/form-data; boundary=x").body(body)
                .exchange((request, response) -> new Answer(response.getStatusCode().value(), new String(response.getBody().readAllBytes(), UTF_8)));
    }
}
