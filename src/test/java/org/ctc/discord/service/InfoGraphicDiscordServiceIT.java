package org.ctc.discord.service;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.containing;
import static com.github.tomakehurst.wiremock.client.WireMock.delete;
import static com.github.tomakehurst.wiremock.client.WireMock.deleteRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.patch;
import static com.github.tomakehurst.wiremock.client.WireMock.patchRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.options;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

import com.github.tomakehurst.wiremock.junit5.WireMockExtension;
import java.util.UUID;
import org.ctc.admin.service.InfoGraphicImageService;
import org.ctc.discord.model.DiscordPostType;
import org.ctc.discord.repository.DiscordPostRepository;
import org.ctc.domain.exception.BusinessRuleException;
import org.ctc.domain.model.InfoGraphicContent;
import org.ctc.domain.model.Season;
import org.ctc.domain.repository.SeasonRepository;
import org.ctc.domain.service.InfoGraphicService;
import org.ctc.domain.service.SeasonManagementService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

@SpringBootTest
@ActiveProfiles("dev")
@Tag("integration")
class InfoGraphicDiscordServiceIT {
    private static final String WEBHOOK_PATH = "/api/v10/webhooks/100/abc";

    @RegisterExtension
    static WireMockExtension wm = WireMockExtension.newInstance().options(options().dynamicPort()).build();

    @DynamicPropertySource
    static void overrideDiscordConfig(DynamicPropertyRegistry registry) {
        registry.add("app.discord.base-url", () -> wm.baseUrl() + "/api/v10");
        registry.add("app.discord.bot-token", () -> "test-bot-token");
        registry.add("app.discord.allowed-hosts", () -> "discord.com,localhost,127.0.0.1");
        registry.add("app.discord.rate-limit.jitter-ms", () -> "0");
        registry.add("app.discord.rate-limit.fivexx-backoff-ms", () -> "10,10,10");
    }

    @Autowired InfoGraphicDiscordService service;
    @Autowired InfoGraphicService graphics;
    @Autowired org.ctc.admin.service.InfoGraphicAdminService admin;
    @Autowired DiscordGlobalConfigService config;
    @Autowired org.ctc.discord.repository.DiscordGlobalConfigRepository configRepository;
    @Autowired DiscordPostRepository postRepository;
    @Autowired SeasonRepository seasons;
    @Autowired SeasonManagementService seasonManagement;
    @MockitoBean InfoGraphicImageService images;

    private Season season;
    private String previousWebhook;

    @BeforeEach
    void setUp() throws Exception {
        wm.resetAll();
        when(images.bytes(any())).thenReturn(new byte[]{(byte) 0x89, 'P', 'N', 'G'});
        var current = config.getOrInitialize();
        previousWebhook = current.getInfoGraphicsWebhookUrl();
        setWebhook(wm.baseUrl() + WEBHOOK_PATH);
        var value = new Season();
        value.setName("Test-Info Discord " + UUID.randomUUID());
        value.setYear(2097);
        value.setNumber(1);
        season = seasons.saveAndFlush(value);
    }

    @AfterEach
    void tearDown() {
        for (var graphic : graphics.list(season.getId())) {
            postRepository.deleteAll(postRepository.findByPostTypeAndInfoGraphicId(DiscordPostType.INFO_GRAPHIC, graphic.getId()));
        }
        seasonManagement.delete(season.getId());
        setWebhook(previousWebhook);
    }

    @Test
    void givenNewGraphic_whenPostedTwice_thenFirstExecutesAndSecondEditsTheSameMessage() throws Exception {
        // given
        var graphic = graphics.create(season.getId(), content(), false);
        wm.stubFor(post(urlPathEqualTo(WEBHOOK_PATH)).willReturn(okJson("{\"id\":\"200\",\"channel_id\":\"300\"}")));
        wm.stubFor(patch(urlPathEqualTo(WEBHOOK_PATH + "/messages/200")).willReturn(okJson("{\"id\":\"200\",\"channel_id\":\"300\"}")));

        // when
        service.post(graphic.getId());
        service.post(graphic.getId());

        // then
        wm.verify(1, postRequestedFor(urlPathEqualTo(WEBHOOK_PATH)).withHeader("Content-Type", containing("multipart/form-data")));
        wm.verify(1, patchRequestedFor(urlPathEqualTo(WEBHOOK_PATH + "/messages/200")));
        assertThat(service.postedIds(season.getId())).containsExactly(graphic.getId());
    }

    @Test
    void givenMessageDeletedInDiscord_whenPostingAgain_thenANewMessageReplacesTheStaleReference() throws Exception {
        // given
        var graphic = graphics.create(season.getId(), content(), false);
        wm.stubFor(post(urlPathEqualTo(WEBHOOK_PATH)).willReturn(okJson("{\"id\":\"201\",\"channel_id\":\"300\"}")));
        service.post(graphic.getId());
        wm.stubFor(patch(urlPathEqualTo(WEBHOOK_PATH + "/messages/201")).willReturn(aResponse().withStatus(404)
                .withHeader("Content-Type", "application/json").withBody("{\"message\":\"Unknown Message\",\"code\":10008}")));
        wm.stubFor(post(urlPathEqualTo(WEBHOOK_PATH)).willReturn(okJson("{\"id\":\"202\",\"channel_id\":\"300\"}")));

        // when
        var reposted = service.post(graphic.getId());

        // then
        assertThat(reposted.getMessageId()).isEqualTo("202");
        assertThat(postRepository.findByPostTypeAndInfoGraphicId(DiscordPostType.INFO_GRAPHIC, graphic.getId()))
                .extracting(p -> p.getMessageId()).containsExactly("202");
    }

    @Test
    void givenPostedGraphic_whenDeletingItsMessages_thenWebhookDeleteAndNoReferenceLeft() throws Exception {
        // given
        var graphic = graphics.create(season.getId(), content(), false);
        wm.stubFor(post(urlPathEqualTo(WEBHOOK_PATH)).willReturn(okJson("{\"id\":\"203\",\"channel_id\":\"300\"}")));
        wm.stubFor(delete(urlPathEqualTo(WEBHOOK_PATH + "/messages/203")).willReturn(aResponse().withStatus(204)));
        service.post(graphic.getId());

        // when
        service.deleteMessages(graphic.getId());

        // then
        wm.verify(1, deleteRequestedFor(urlPathEqualTo(WEBHOOK_PATH + "/messages/203")));
        assertThat(service.postedIds(season.getId())).isEmpty();
    }

    @Test
    void givenSecondPostFails_whenPostingAll_thenTheFirstMessageStaysRecorded() {
        // given
        var created = graphics.createDefaults(season.getId(), org.ctc.domain.service.InfoGraphicDefaults.CTC_2027);
        wm.stubFor(post(urlPathEqualTo(WEBHOOK_PATH)).inScenario("post-all")
                .whenScenarioStateIs(com.github.tomakehurst.wiremock.stubbing.Scenario.STARTED)
                .willReturn(okJson("{\"id\":\"204\",\"channel_id\":\"300\"}")).willSetStateTo("failing"));
        wm.stubFor(post(urlPathEqualTo(WEBHOOK_PATH)).inScenario("post-all").whenScenarioStateIs("failing")
                .willReturn(aResponse().withStatus(500)));

        // when / then
        assertThatThrownBy(() -> admin.postAll(season.getId())).isInstanceOf(org.ctc.discord.exception.DiscordApiException.class);
        assertThat(service.postedIds(season.getId()))
                .as("a message Discord accepted keeps its reference when a later graphic fails")
                .containsExactly(created.getFirst().getId());
    }

    @Test
    void givenNoWebhook_whenPosting_thenRejectedWithTheReason() {
        // given
        var graphic = graphics.create(season.getId(), content(), false);
        setWebhook("");

        // when / then
        assertThat(service.unavailableReason()).isPresent();
        assertThatThrownBy(() -> service.post(graphic.getId())).isInstanceOf(BusinessRuleException.class);
    }

    private void setWebhook(String url) {
        var current = config.getOrInitialize();
        current.setInfoGraphicsWebhookUrl(url == null ? "" : url);
        configRepository.save(current);
    }

    private static InfoGraphicContent content() {
        return InfoGraphicContent.of("Quick", "Facts", "Game On!", "One\nTwo");
    }
}
