package org.ctc.signup.web;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.spi.ThrowableProxyUtil;
import ch.qos.logback.core.read.ListAppender;
import com.zaxxer.hikari.HikariDataSource;
import jakarta.persistence.EntityManagerFactory;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.Socket;
import java.net.URI;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.UnaryOperator;
import java.util.stream.IntStream;
import org.ctc.TestHelper;
import org.ctc.backup.lock.ImportLockService;
import org.ctc.domain.exception.ConversionUnavailableException;
import org.ctc.domain.model.Season;
import org.ctc.domain.model.SignupStatus;
import org.ctc.domain.model.SignupWindow;
import org.ctc.domain.repository.SeasonRepository;
import org.ctc.domain.repository.TeamSignupRepository;
import org.ctc.domain.service.PngConverter;
import org.ctc.domain.service.SeasonManagementService;
import org.ctc.testsupport.TestImages;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.client.RestClient;

/** Sends real requests, because the filters, the server's limits and the error dispatch decide what a stranger sees. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.datasource.url=jdbc:h2:mem:signupendpoint;DB_CLOSE_DELAY=-1",
        "spring.datasource.driver-class-name=org.h2.Driver", "spring.datasource.username=sa", "spring.datasource.password=",
        "spring.jpa.hibernate.ddl-auto=validate", "spring.flyway.locations=classpath:db/migration",
        "logging.config=classpath:logback-test.xml", "ctc.outbound.enabled=false",
        "server.forward-headers-strategy=framework", "app.upload-dir=target/signup-endpoint/uploads", "ctc.site.public-base-url=https://site.example.test/ctc/",
        "spring.security.user.name=test-admin", "spring.security.user.password=test-password"})
@ActiveProfiles("prod")
@Import(SignupEndpointIT.ObservedConverter.class)
@Tag("integration")
class SignupEndpointIT {

    private static final String WEBSITE = "https://site.example.test";
    private static final int THREE_MEGABYTES = 3 * 1024 * 1024;
    private static final String PERSON = "Zacharias Private";
    private static final AtomicInteger CLIENTS = new AtomicInteger();

    @LocalServerPort int port;
    @Autowired SeasonManagementService seasonService;
    @Autowired SeasonRepository seasons;
    @Autowired TeamSignupRepository signups;
    @Autowired TransactionTemplate tx;
    @Autowired TestHelper helper;
    @Autowired JdbcTemplate jdbc;
    @Autowired ImportLockService imports;
    @Autowired ObservedConverter converter;
    @Autowired HikariDataSource database;
    @Autowired EntityManagerFactory entityManagers;

    /** Every test is another client of the trusted local proxy, so their limits do not add up. */
    private final String client = "203.0.113." + CLIENTS.incrementAndGet();
    private Season season;

    private record Answer(int status, String body, HttpHeaders headers) { }

    @TestConfiguration
    static class ObservedConverter {
        volatile UnaryOperator<byte[]> conversion = UnaryOperator.identity();
        final AtomicInteger calls = new AtomicInteger();

        @Bean
        @Primary
        PngConverter observedPngConverter() {
            return new PngConverter() {
                @Override
                public byte[] toPng(byte[] image) {
                    return image;
                }

                @Override
                public byte[] reencode(byte[] image, int maxSide, int maxResultSide) {
                    calls.incrementAndGet();
                    return conversion.apply(image);
                }
            };
        }
    }

    @BeforeEach
    void openSeason() {
        converter.conversion = UnaryOperator.identity();
        converter.calls.set(0);
        season = seasonService.save(null, "Test Signup Endpoint " + UUID.randomUUID().toString().substring(0, 8), 2092, 1, "", false);
        window(new SignupWindow(true, Instant.parse("2092-01-31T20:00:00Z")));
    }

    @AfterEach
    void removeSeason() {
        imports.unlock();
        tx.executeWithoutResult(status -> {
            signups.deleteAll(signups.findBySeasonId(season.getId()));
            signups.flush();
            seasons.findById(season.getId()).ifPresent(helper::deleteSeasonCascade);
        });
    }

    @Test
    void givenOpenSeason_whenReadingTheState_thenSeasonAndClosingTimeAreNamed() {
        // when
        var answer = send(HttpMethod.GET, "/signup/state", WEBSITE);

        // then
        assertThat(answer.status()).isEqualTo(200);
        assertThat(answer.body()).isEqualTo("{\"open\":true,\"season\":\"" + season.title() + "\",\"closesAt\":\"2092-01-31T20:00:00Z\"}");
        assertThat(answer.headers().getAccessControlAllowOrigin()).isEqualTo(WEBSITE);
        assertThat(answer.headers().getCacheControl()).contains("no-store");
        assertThat(answer.headers().get(HttpHeaders.SET_COOKIE)).isNull();
    }

    @Test
    void givenOpenSeasonWithARulebook_whenReadingTheState_thenItsAddressIsNamed() {
        // given
        tx.executeWithoutResult(status -> seasons.findById(season.getId()).orElseThrow().setRulebookUrl("https://docs.example.test/rules?tab=t.0"));

        // when / then
        assertThat(send(HttpMethod.GET, "/signup/state", WEBSITE).body()).endsWith(",\"rulebook\":\"https://docs.example.test/rules?tab=t.0\"}");
    }

    @Test
    void givenClosedSeason_whenReadingTheStateAndSubmitting_thenBothSayClosed() {
        // given
        window(new SignupWindow(false, null));

        // when / then
        assertThat(send(HttpMethod.GET, "/signup/state", WEBSITE).body()).isEqualTo("{\"open\":false}");
        var answer = submit(json("Test Team", "TT"), null);
        assertThat(answer.status()).isEqualTo(409);
        assertThat(answer.body()).isEqualTo("{\"message\":\"Signups are closed.\"}");
    }

    @Test
    void givenCompleteSignupWithLogo_whenSubmitting_thenStoredAndConfirmed() {
        // when
        var answer = submit(json(" Test  Team ", "TT"), TestImages.png(64, 48));

        // then
        assertThat(answer.status()).isEqualTo(201);
        assertThat(answer.body()).isEqualTo("{\"team\":\"Test Team\"}");
        assertThat(answer.headers().getAccessControlAllowOrigin()).isEqualTo(WEBSITE);
        assertThat(answer.headers().get(HttpHeaders.SET_COOKIE)).isNull();
        assertThat(signups.findBySeasonId(season.getId())).singleElement().satisfies(signup -> {
            assertThat(signup.getStatus()).isEqualTo(SignupStatus.OPEN);
            assertThat(signup.getLogoUrl()).startsWith("/uploads/signups/" + signup.getId() + "/");
            assertThat(send(HttpMethod.GET, signup.getLogoUrl(), null).status()).as("the logo stays behind the login").isEqualTo(401);
        });
    }

    @Test
    void givenTwoHundredPeople_whenSubmitting_thenOneJsonPartCarriesThem() {
        // given
        String casters = ",{\"role\":\"BROADCASTER\",\"name\":\"Test Caster\"}".repeat(198);

        // when / then
        assertThat(submit(json("Test Team", "TT").replace("]", casters + "]"), null).status()).isEqualTo(201);
        assertThat(submit(json("Test Other", "TO").replace("]", casters + ",{}]"), null).body())
                .isEqualTo("{\"field\":\"people\",\"message\":\"A signup can name at most 200 people.\"}");
    }

    @Test
    void givenInvalidOrRepeatedSignup_whenSubmitting_thenTheFieldIsNamed() {
        // when / then
        var invalid = submit(json(" ", "TT"), null);
        assertThat(invalid.status()).isEqualTo(400);
        assertThat(invalid.body()).isEqualTo("{\"field\":\"name\",\"message\":\"Team name is required.\"}");
        assertThat(submit(json("Test Team", "TT"), null).status()).isEqualTo(201);
        var repeated = submit(json("TEST TEAM", "T2"), null);
        assertThat(repeated.status()).isEqualTo(409);
        assertThat(repeated.body()).isEqualTo("{\"field\":\"name\",\"message\":\"A team with this name has already signed up.\"}");
    }

    @Test
    void givenLogoAboveTwoMegabytes_whenSubmitting_thenTheLogoIsRefusedAndNothingStored() {
        // when
        var answer = submit(json("Test Team", "TT"), new byte[2 * 1024 * 1024 + 1]);

        // then
        assertThat(answer.status()).isEqualTo(400);
        assertThat(answer.body()).isEqualTo("{\"field\":\"logo\",\"message\":\"The logo is larger than 2 MB.\"}");
        assertThat(signups.findBySeasonId(season.getId())).isEmpty();
    }

    @Test
    void givenForeignOrigin_whenCalling_thenNoPermissionAndNothingStored() {
        for (var origin : List.of("https://evil.example", "http://site.example.test", "https://site.example.test:8443", "null")) {
            // when / then
            assertThat(send(HttpMethod.GET, "/signup/state", origin).headers().getAccessControlAllowOrigin()).as(origin).isNull();
            assertThat(preflight("/signup", "POST", origin).headers().getAccessControlAllowOrigin()).as(origin).isNull();
            var answer = submit(json("Test Team", "TT"), null, client, origin);
            assertThat(answer.status()).as(origin).isEqualTo(403);
            assertThat(answer.headers().getAccessControlAllowOrigin()).as(origin).isNull();
        }
        assertThat(signups.findBySeasonId(season.getId())).isEmpty();
    }

    @Test
    void givenWebsite_whenAskingForPermission_thenOnlyTheTwoRequestsGetIt() {
        // when / then
        assertThat(preflight("/signup", "POST", WEBSITE).headers().getAccessControlAllowOrigin()).isEqualTo(WEBSITE);
        assertThat(preflight("/signup/state", "GET", WEBSITE).headers().getAccessControlAllowOrigin()).isEqualTo(WEBSITE);
        assertThat(preflight("/signup", "DELETE", WEBSITE).headers().getAccessControlAllowOrigin()).isNull();
        assertThat(preflight("/signup/other", "POST", WEBSITE).headers().getAccessControlAllowOrigin()).isNull();
        assertThat(preflight("/admin/signups", "POST", WEBSITE).headers().getAccessControlAllowOrigin()).isNull();
    }

    @Test
    void givenAnyOtherRequestBelowSignup_whenSending_thenRefusedWithoutAdminPageOrCookie() {
        for (var request : List.of("GET /signup", "HEAD /signup", "PUT /signup", "DELETE /signup", "PATCH /signup", "GET /signup/", "GET /signup/other",
                "GET /signup/state/", "GET /signup/state/x", "HEAD /signup/state", "DELETE /signup/state", "GET /signup/state;a=b", "GET /signup;x",
                "GET /signup//state", "GET /%73ignup", "GET /%73ignup/other", "PUT /%73ignup", "GET /signup%2Fstate", "GET //signup", "GET //%73ignup/state",
                "GET /%73ignup;x=1", "GET /signup/%zz", "GET /signup/%", "GET /%73ignup/%c3%28", "GET /%6Cive", "GET /%6Cive/unknown/path", "POST /%6Cive/x",
                "GET //live/x", "GET /%6Cive;x=1", "GET /live%2Fx", "GET /live/%zz", "GET /signup/%2e%2e/admin", "GET /signup/%2Fadmin", "TRACE /signup")) {
            // when
            var answer = raw(request, "", new byte[0]);

            // then
            assertThat(status(answer)).as(request).isBetween(400, 499);
            assertThat(answer).as(request).doesNotContain("CTC Admin", "/admin", "WWW-Authenticate", "Set-Cookie", "Exception");
        }
        assertThat(status(raw("POST /signup/state", "Content-Length: 0\r\n", new byte[0]))).isEqualTo(403);
        assertThat(status(raw("POST /signup/other", "Content-Length: 0\r\n", new byte[0]))).isEqualTo(403);
    }

    @Test
    void givenEncodedAddress_whenTheHandlerRefusesOrFails_thenTheAnswerIsTheSameAsForThePlainOne() {
        // given
        converter.conversion = image -> {
            throw new IllegalStateException(PERSON);
        };

        // when
        var unreadable = submitTo("/%73ignup", "{", null);
        var invalid = submitTo("/sign%75p", json(" ", "TT"), null);
        var broken = submitTo("/%73%69gnup", json("Test Team", "TT"), TestImages.png(64, 48));

        // then
        assertThat(unreadable.status()).isEqualTo(400);
        assertThat(unreadable.body()).isEqualTo("{\"message\":\"The signup could not be read.\"}");
        assertThat(invalid.body()).isEqualTo("{\"field\":\"name\",\"message\":\"Team name is required.\"}");
        assertThat(broken.status()).isEqualTo(500);
        assertThat(broken.body()).isEqualTo("{\"message\":\"The signup could not be processed. Please try again later.\"}");
        window(new SignupWindow(false, null));
        assertThat(submitTo("/%73ignup", json("Test Team", "TT"), null).body()).isEqualTo("{\"message\":\"Signups are closed.\"}");
    }

    @Test
    void givenEncodedAddress_whenSubmitting_thenLengthAndCountAreCheckedToo() {
        // when / then
        String head = "Content-Type: multipart/form-data; boundary=x\r\n";
        assertThat(status(raw("POST /%73ignup", head + "Transfer-Encoding: chunked\r\n", new byte[0]))).isEqualTo(411);
        assertThat(status(raw("POST /%73ignup", head + "Content-Length: " + (THREE_MEGABYTES + 1) + "\r\n", new byte[0]))).isEqualTo(413);
        for (int i = 0; i < 5; i++) assertThat(submitTo("/%73ignup", json("Test Team " + i, "T" + i), null).status()).isEqualTo(201);
        assertThat(submit(json("Test Team 5", "T5"), null).status()).as("counted together with the plain address").isEqualTo(429);
        assertThat(submitTo("/signu%70", json("Test Team 5", "T5"), null).status()).isEqualTo(429);
    }

    @Test
    void givenEncodedAddress_whenReadingTheStateOrTheLivePage_thenTheirLimitsCountIt() {
        // given
        for (int i = 0; i < 60; i++) {
            assertThat(send(HttpMethod.GET, "/%73ignup/state", WEBSITE).status()).isEqualTo(200);
            assertThat(send(HttpMethod.GET, "/signup/st%61te", WEBSITE).status()).isEqualTo(200);
            assertThat(send(HttpMethod.GET, "/%6Cive/live.css", null).status()).isEqualTo(200);
            assertThat(send(HttpMethod.GET, "/live/live.css", null).status()).isEqualTo(200);
        }

        // when / then
        assertThat(send(HttpMethod.GET, "/%73ignup/state", WEBSITE).status()).isEqualTo(429);
        assertThat(send(HttpMethod.GET, "/%6Cive/live.css", null).status()).isEqualTo(429);
    }

    @Test
    void givenEncodedAddress_whenTheLogoIsConverted_thenNoSessionIsOpen() {
        // given
        var open = new ArrayList<Boolean>();
        converter.conversion = image -> {
            open.add(TransactionSynchronizationManager.hasResource(entityManagers));
            return image;
        };

        // when
        submitTo("/%73ignup", json("Test Team", "TT"), TestImages.png(64, 48));

        // then
        assertThat(open).containsExactly(false);
    }

    @Test
    void givenNoCredentials_whenCallingTheRestOfTheApplication_thenItStaysLocked() {
        for (var path : List.of("/admin/signups", "/admin/seasons", "/signups", "/uploads/signups/x/logo.png", "/racecast/v1/events",
                "/%61dmin/signups", "/uploads/%73ignups/x/logo.png")) {
            // when / then
            assertThat(send(HttpMethod.GET, path, WEBSITE).status()).as(path).isEqualTo(401);
        }
    }

    @Test
    void givenUnknownOrExcessiveLength_whenSubmitting_thenRefusedByTheHeadersAlone() {
        // when / then
        String head = "Content-Type: multipart/form-data; boundary=x\r\n";
        var unknown = raw("POST /signup", head + "Transfer-Encoding: chunked\r\n", new byte[0]);
        assertThat(status(unknown)).isEqualTo(411);
        assertThat(unknown).contains("\"message\":\"The length of the signup is missing.\"", "Access-Control-Allow-Origin: " + WEBSITE);
        var excessive = raw("POST /signup", head + "Content-Length: " + (THREE_MEGABYTES + 1) + "\r\n", new byte[0]);
        assertThat(status(excessive)).isEqualTo(413);
        assertThat(excessive).contains("\"message\":\"The signup is larger than 3 MB.\"", "Access-Control-Allow-Origin: " + WEBSITE);
        assertThat(status(raw("POST /signup", head, new byte[0]))).as("no length at all").isEqualTo(411);
    }

    @Test
    void givenLengthAndChunksTogether_whenSubmitting_thenTheChunksCountAndTheLengthIsMissing() {
        // when
        var answer = raw("POST /signup", "Content-Type: multipart/form-data; boundary=x\r\nContent-Length: 10\r\nTransfer-Encoding: chunked\r\n", new byte[0]);

        // then
        assertThat(status(answer)).isEqualTo(411);
    }

    @Test
    void givenSignupOfExactlyThreeMegabytes_whenSubmitting_thenItsContentDecides() {
        // given
        byte[] small = multipart(json("Test Team", "TT"), new byte[0]);
        byte[] full = multipart(json("Test Team", "TT"), new byte[THREE_MEGABYTES - small.length]);

        // when / then
        assertThat(full).hasSize(THREE_MEGABYTES);
        assertThat(submitBody(full, client, WEBSITE).body()).contains("The logo is larger than 2 MB.");
    }

    @Test
    void givenFiveSignupsInAnHour_whenTheSixthComes_thenOnlyThisClientWaitsAndTheConverterIsNotReached() {
        // given
        for (int i = 0; i < 5; i++) assertThat(submit(json("Test Team " + i, "T" + i), null).status()).isEqualTo(201);

        // when
        var sixth = submit(json("Test Team 5", "T5"), TestImages.png(64, 48));

        // then
        assertThat(sixth.status()).isEqualTo(429);
        assertThat(sixth.body()).matches("\\{\"message\":\"Too many signups were sent from your connection\\. Please try again in (59|60) minutes\\.\"}");
        assertThat(sixth.headers().getAccessControlAllowOrigin()).as("the page can read the refusal").isEqualTo(WEBSITE);
        assertThat(sixth.headers().getAccessControlExposeHeaders()).containsExactly("Retry-After");
        assertThat(sixth.headers().getFirst("X-Content-Type-Options")).isEqualTo("nosniff");
        assertThat(sixth.headers().getCacheControl()).isEqualTo("no-store");
        assertThat(Integer.parseInt(sixth.headers().getFirst(HttpHeaders.RETRY_AFTER))).isBetween(3500, 3600);
        assertThat(converter.calls).as("conversions").hasValue(0);
        assertThat(send(HttpMethod.GET, "/signup/state", WEBSITE).status()).as("the state has its own count").isEqualTo(200);
        assertThat(send(HttpMethod.GET, "/live/live.css", null).status()).as("live has its own count").isEqualTo(200);
        assertThat(submit(json("Test Team 6", "T6"), null, "198.51.100.200", WEBSITE).status()).as("another client").isEqualTo(201);
    }

    @Test
    void givenManyRefusedAttempts_whenTheSignupIsRight_thenItIsStoredAndATypoNeverReachesTheConverter() {
        // given
        for (int i = 0; i < 12; i++) assertThat(submit(json(" ", "TT"), TestImages.png(64, 48)).status()).isEqualTo(400);
        assertThat(converter.calls).as("conversions for a missing name").hasValue(0);

        // when / then
        assertThat(submit(json("Test Team", "TT"), null).status()).isEqualTo(201);
    }

    @Test
    void givenThirtyAttempts_whenAnotherComes_thenItIsRefusedBeforeItsBodyIsRead() {
        // given
        for (int i = 0; i < 30; i++) assertThat(submit(json(" ", "TT"), null).status()).isEqualTo(400);

        // when
        var answer = raw("POST /signup", "Content-Type: multipart/form-data; boundary=x\r\nContent-Length: 1000\r\n", new byte[0]);

        // then
        assertThat(status(answer)).isEqualTo(429);
        assertThat(answer).contains("Too many attempts from your connection. Please try again in ", "Access-Control-Allow-Origin: " + WEBSITE);
    }

    @Test
    void givenFiveFilledHiddenFields_whenAnotherSignupComes_thenTheyCountLikeStoredOnes() {
        // given
        String bot = json("Test Bot", "TB").replaceFirst("\\{", "{\"ctcNote\":\"https://spam.example\",");
        for (int i = 0; i < 5; i++) assertThat(submit(bot, null).status()).isEqualTo(201);

        // when / then
        assertThat(submit(bot, null).status()).isEqualTo(429);
    }

    @Test
    void givenLivePageAtItsLimit_whenSigningUp_thenTheSignupHasItsOwnCount() {
        // given
        for (int i = 0; i < 120; i++) send(HttpMethod.GET, "/live/live.css", null);

        // when / then
        assertThat(send(HttpMethod.GET, "/live/live.css", null).status()).isEqualTo(429);
        assertThat(send(HttpMethod.GET, "/signup/state", WEBSITE).status()).isEqualTo(200);
        assertThat(submit(json("Test Team", "TT"), null).status()).isEqualTo(201);
    }

    @Test
    void givenTooManyStateRequests_whenReadingTheState_thenTheClientWaits() {
        // given
        for (int i = 0; i < 120; i++) assertThat(send(HttpMethod.GET, "/signup/state", WEBSITE).status()).isEqualTo(200);

        // when / then
        assertThat(send(HttpMethod.GET, "/signup/state", WEBSITE).status()).isEqualTo(429);
        assertThat(submit(json("Test Team", "TT"), null).status()).as("a signup is still possible").isEqualTo(201);
    }

    @Test
    void givenFilledHiddenField_whenSubmitting_thenItLooksStoredButIsNot() {
        // when
        var answer = submit(json("Test Bot", "TB").replaceFirst("\\{", "{\"ctcNote\":\"https://spam.example\","), TestImages.png(64, 48));

        // then
        assertThat(answer.status()).isEqualTo(201);
        assertThat(answer.body()).isEqualTo("{\"team\":\"Test Bot\"}");
        assertThat(signups.findBySeasonId(season.getId())).isEmpty();
        assertThat(converter.calls).hasValue(0);
    }

    @Test
    void givenFilledHiddenField_whenSignupsAreClosedOrTheFormIsWrong_thenItIsRefusedLikeAnyOther() {
        // given
        String bot = "{\"ctcNote\":\"x\",";

        // when / then
        assertThat(submit(json("Test   Bot", "TB").replaceFirst("\\{", bot), null).body()).isEqualTo("{\"team\":\"Test Bot\"}");
        assertThat(submit(json("n".repeat(200), "TB").replaceFirst("\\{", bot), null).status()).isEqualTo(400);
        window(new SignupWindow(false, null));
        assertThat(submit(json("Test Bot", "TB").replaceFirst("\\{", bot), null).status()).isEqualTo(409);
    }

    @Test
    void givenTwoHundredOpenSignups_whenAnotherComes_thenItIsUnavailableAndSaysSo() {
        // given
        var now = Timestamp.from(Instant.now());
        jdbc.batchUpdate("insert into team_signups(id,season_id,name,short_name,submitted_at,created_at,updated_at) values(?,?,?,?,?,?,?)",
                IntStream.range(0, 200).mapToObj(i -> new Object[] {UUID.randomUUID(), season.getId(), "Seed " + i, "S" + i, now, now, now}).toList());

        // when
        var answer = submit(json("Test Team", "TT"), TestImages.png(64, 48));

        // then
        assertThat(answer.status()).isEqualTo(503);
        assertThat(answer.body()).isEqualTo("{\"message\":\"No more signups can be taken at the moment. Please try again later.\"}");
        assertThat(converter.calls).hasValue(0);
    }

    @Test
    void givenBackupImport_whenCalling_thenBothRequestsAreUnavailableAndNothingIsStored() {
        // given
        assertThat(imports.tryLock()).isTrue();

        // when
        var answer = submit(json("Test Team", "TT"), TestImages.png(64, 48));

        // then
        assertThat(answer.status()).isEqualTo(503);
        assertThat(answer.body()).isEqualTo("{\"message\":\"Signups are currently unavailable. Please try again later.\"}");
        assertThat(send(HttpMethod.GET, "/signup/state", WEBSITE).status()).isEqualTo(503);
        assertThat(converter.calls).hasValue(0);
        assertThat(signups.findBySeasonId(season.getId())).isEmpty();
    }

    @Test
    void givenLogoBeingConverted_whenAnImportStarts_thenItDoesNotWaitAndTheSignupIsNotStored() throws Exception {
        // given
        var started = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        converter.conversion = image -> {
            started.countDown();
            awaitQuietly(release);
            return image;
        };
        try (var worker = Executors.newSingleThreadExecutor()) {
            var answer = worker.submit(() -> submit(json("Test Team", "TT"), TestImages.png(64, 48)));
            assertThat(started.await(20, TimeUnit.SECONDS)).isTrue();

            // when
            assertThat(imports.tryLock()).isTrue();
            long start = System.nanoTime();
            imports.awaitWritersDrained();
            var waited = Duration.ofNanos(System.nanoTime() - start);
            release.countDown();

            // then
            assertThat(waited).isLessThan(Duration.ofSeconds(5));
            assertThat(answer.get(20, TimeUnit.SECONDS).status()).isEqualTo(503);
            assertThat(signups.findBySeasonId(season.getId())).isEmpty();
        } finally {
            release.countDown();
        }
    }

    @Test
    void givenLogoBeingConverted_whenLookingAtTheDatabase_thenTheRequestHoldsNoConnection() {
        // given
        var seen = new ArrayList<String>();
        converter.conversion = image -> {
            if (TransactionSynchronizationManager.hasResource(entityManagers)) seen.add("an open session");
            if (TransactionSynchronizationManager.isActualTransactionActive()) seen.add("a transaction");
            // Background jobs borrow connections for a moment, the request would keep its own.
            await().atMost(Duration.ofSeconds(10)).until(() -> database.getHikariPoolMXBean().getActiveConnections() == 0);
            return image;
        };

        // when
        var answer = submit(json("Test Team", "TT"), TestImages.png(64, 48));

        // then
        assertThat(seen).as("held during the conversion").isEmpty();
        assertThat(answer.status()).isEqualTo(201);
    }

    @Test
    void givenCrashedBrowserOrBrokenServer_whenSubmitting_thenTheLogoIsNotBlamed() {
        // given
        converter.conversion = image -> {
            throw new ConversionUnavailableException("The PNG image could not be converted");
        };

        // when
        var crashed = submit(json("Test Team", "TT"), TestImages.png(64, 48));

        // then
        assertThat(crashed.status()).isEqualTo(503);
        assertThat(crashed.body()).isEqualTo("{\"message\":\"The logo cannot be processed at the moment. Please try again later.\"}");

        // given
        converter.conversion = image -> {
            throw new UncheckedIOException(new IOException("disk"));
        };

        // when
        var broken = submit(json("Test Team", "TT"), TestImages.png(64, 48));

        // then
        assertThat(broken.status()).isEqualTo(500);
        assertThat(broken.body()).isEqualTo("{\"message\":\"The signup could not be processed. Please try again later.\"}");
        assertThat(signups.findBySeasonId(season.getId())).isEmpty();
    }

    @Test
    void givenAnyOutcome_whenSubmitting_thenNoLogLineOrRefusalNamesAPerson() {
        // given
        var log = new ListAppender<ILoggingEvent>();
        var root = (Logger) LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME);
        var own = (Logger) LoggerFactory.getLogger("org.ctc");
        var ownLevel = own.getLevel();
        own.setLevel(Level.DEBUG);
        var rootLevel = root.getLevel();
        root.setLevel(Level.INFO);
        log.start();
        root.addAppender(log);
        var answers = new ArrayList<Answer>();
        try {
            // when
            answers.add(submit(json("Test Team", "TT"), null));
            answers.add(submit(json("Test Team", "TT"), null));
            answers.add(submit(json("Test Other", "TO").replace("\"STEWARD\"", "\"" + PERSON + "\""), null));
            answers.add(submit(json("Test Other", "TO").replace("\"}]", "\"}"), null));
            answers.add(submitWithPrefix("/a%20b", "{\"people\":[{\"role\":\"" + PERSON + "\"}]}"));
            answers.add(submitWithPrefix("/admin%20x", "{\"" + PERSON));
            converter.conversion = image -> {
                throw new IllegalStateException(PERSON);
            };
            answers.add(submit(json("Test Third", "T3"), TestImages.png(64, 48)));
        } finally {
            root.detachAppender(log);
            own.setLevel(ownLevel);
            root.setLevel(rootLevel);
        }

        // then
        assertThat(answers).extracting(Answer::status).containsExactly(201, 409, 400, 400, 400, 400, 500);
        assertThat(answers).extracting(Answer::body).noneMatch(body -> body.contains(PERSON) || body.contains("admin"));
        var lines = List.copyOf(log.list).stream()
                .map(event -> event.getFormattedMessage() + (event.getThrowableProxy() == null ? "" : ThrowableProxyUtil.asString(event.getThrowableProxy())))
                .toList();
        assertThat(lines).as("the log is observed").anyMatch(line -> line.contains("Stored team signup"));
        assertThat(lines).noneMatch(line -> line.contains(PERSON) || line.contains("private.discord"));
    }

    private static void awaitQuietly(CountDownLatch latch) {
        try {
            assertThat(latch.await(20, TimeUnit.SECONDS)).isTrue();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    private void window(SignupWindow window) {
        season = seasonService.save(season.getId(), season.getName(), 2092, 1, "", false, null, null, null, null, null, window);
    }

    private static String json(String name, String shortName) {
        return """
                {"name":"%s","shortName":"%s","primaryColor":"#ffdd00","people":[
                {"role":"MANAGER","name":"%s","discordName":"private.discord"},
                {"role":"STEWARD","name":"%s"}]}""".formatted(name, shortName, PERSON, PERSON);
    }

    private static byte[] multipart(String json, byte[] logo) {
        byte[] start = ("--x\r\nContent-Disposition: form-data; name=\"signup\"; filename=\"blob\"\r\nContent-Type: application/json\r\n\r\n" + json + "\r\n")
                .getBytes(UTF_8);
        byte[] file = logo == null ? new byte[0] : TestImages.concat(
                "--x\r\nContent-Disposition: form-data; name=\"logo\"; filename=\"logo.png\"\r\nContent-Type: image/png\r\n\r\n".getBytes(UTF_8), logo,
                "\r\n".getBytes(UTF_8));
        return TestImages.concat(start, file, "--x--\r\n".getBytes(UTF_8));
    }

    private Answer submit(String json, byte[] logo) {
        return submit(json, logo, client, WEBSITE);
    }

    private Answer submit(String json, byte[] logo, String from, String origin) {
        return submitBody(multipart(json, logo), from, origin);
    }

    private Answer submitTo(String path, String json, byte[] logo) {
        return submitBody(path, multipart(json, logo), client, WEBSITE);
    }

    private Answer submitWithPrefix(String prefix, String json) {
        return RestClient.create().post().uri(uri("/signup")).header(HttpHeaders.CONTENT_TYPE, "multipart/form-data; boundary=x")
                .header("X-Forwarded-For", client).header("X-Forwarded-Prefix", prefix).body(multipart(json, null))
                .exchange((request, response) -> new Answer(response.getStatusCode().value(),
                        new String(response.getBody().readAllBytes(), UTF_8), response.getHeaders()));
    }

    private Answer submitBody(byte[] body, String from, String origin) {
        return submitBody("/signup", body, from, origin);
    }

    private Answer submitBody(String path, byte[] body, String from, String origin) {
        return RestClient.create().post().uri(uri(path))
                .header(HttpHeaders.CONTENT_TYPE, "multipart/form-data; boundary=x").header(HttpHeaders.ORIGIN, origin).header("X-Forwarded-For", from)
                .body(body).exchange((request, response) -> new Answer(response.getStatusCode().value(),
                        new String(response.getBody().readAllBytes(), UTF_8), response.getHeaders()));
    }

    private Answer send(HttpMethod method, String path, String origin) {
        return RestClient.create().method(method).uri(uri(path)).headers(headers -> {
            headers.set("X-Forwarded-For", client);
            headers.set(HttpHeaders.ACCEPT, "text/html,application/xhtml+xml,*/*;q=0.8");
            if (origin != null) headers.set(HttpHeaders.ORIGIN, origin);
        }).exchange((request, response) -> new Answer(response.getStatusCode().value(), new String(response.getBody().readAllBytes(), UTF_8),
                response.getHeaders()));
    }

    private Answer preflight(String path, String method, String origin) {
        return RestClient.create().options().uri(uri(path)).header(HttpHeaders.ORIGIN, origin).header("X-Forwarded-For", client)
                .header(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, method)
                .exchange((request, response) -> new Answer(response.getStatusCode().value(), "", response.getHeaders()));
    }

    private URI uri(String path) {
        return URI.create("http://127.0.0.1:" + port + path);
    }

    /** Sends the headers as they are and reads what the server answers without getting a body. */
    private String raw(String request, String headers, byte[] body) {
        try (var socket = new Socket("127.0.0.1", port)) {
            socket.setSoTimeout(15_000);
            var out = socket.getOutputStream();
            out.write((request + " HTTP/1.1\r\nHost: 127.0.0.1\r\nOrigin: " + WEBSITE + "\r\nAccept: text/html,*/*;q=0.8\r\nX-Forwarded-For: " + client
                    + "\r\nConnection: close\r\n" + headers + "\r\n").getBytes(UTF_8));
            out.write(body);
            out.flush();
            var answer = new StringBuilder();
            byte[] buffer = new byte[8192];
            int read;
            while ((read = socket.getInputStream().read(buffer)) > 0) {
                answer.append(new String(buffer, 0, read, UTF_8));
                if (complete(answer.toString())) break;
            }
            return answer.toString();
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }

    private static boolean complete(String answer) {
        int end = answer.indexOf("\r\n\r\n");
        if (end < 0) return false;
        return answer.lines().filter(line -> line.toLowerCase(Locale.ROOT).startsWith("content-length:"))
                .map(line -> Integer.parseInt(line.substring(15).strip())).findFirst().map(length -> answer.length() >= end + 4 + length).orElse(false);
    }

    private static int status(String answer) {
        assertThat(answer).startsWith("HTTP/1.1 ");
        return Integer.parseInt(answer.substring(9, 12));
    }
}
