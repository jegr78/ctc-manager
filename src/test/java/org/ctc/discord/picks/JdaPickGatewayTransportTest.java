package org.ctc.discord.picks;

import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.JDABuilder;
import net.dv8tion.jda.api.components.Component;
import net.dv8tion.jda.api.entities.Guild;
import net.dv8tion.jda.api.entities.User;
import net.dv8tion.jda.api.events.interaction.ModalInteractionEvent;
import net.dv8tion.jda.api.events.interaction.command.SlashCommandInteractionEvent;
import net.dv8tion.jda.api.events.interaction.component.ButtonInteractionEvent;
import net.dv8tion.jda.api.events.interaction.component.StringSelectInteractionEvent;
import net.dv8tion.jda.api.hooks.ListenerAdapter;
import net.dv8tion.jda.api.interactions.modals.ModalMapping;
import net.dv8tion.jda.api.requests.GatewayIntent;
import org.ctc.integration.OutboundPolicy;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class JdaPickGatewayTransportTest {
    final OutboundPolicy outbound = mock(OutboundPolicy.class);
    final JdaPickGatewayTransport transport = new JdaPickGatewayTransport(outbound);
    final JDABuilder builder = mock(JDABuilder.class, RETURNS_SELF);
    final JDA jda = mock(JDA.class);
    final Consumer<PickGatewayInteraction> receiver = mock(Consumer.class);

    @Test
    void givenOutgoingSession_whenConnectingAndStopping_thenUseLightSdkWithoutMessageContentAndCloseOnlyOwnedClient() throws Exception {
        // given
        when(builder.build()).thenReturn(jda);
        when(jda.awaitShutdown(Duration.ofSeconds(5))).thenReturn(true);
        try (var factory = mockStatic(JDABuilder.class)) {
            factory.when(() -> JDABuilder.createLight(anyString(), any(java.util.Collection.class))).thenReturn(builder);
            // when
            var session = transport.connect("test-token", "100", receiver);
            // then
            assertThat(session).isNotNull();
            verify(outbound).requireEnabled();
            var token = ArgumentCaptor.forClass(String.class);
            var intents = ArgumentCaptor.forClass(java.util.Collection.class);
            factory.verify(() -> JDABuilder.createLight(token.capture(), intents.capture()));
            assertThat(token.getValue()).isEqualTo("test-token");
            assertThat(intents.getValue()).doesNotContain(GatewayIntent.MESSAGE_CONTENT).isEmpty();
            verify(builder).setAutoReconnect(true);
            verify(builder).setEnableShutdownHook(false);
            verify(jda, never()).updateCommands();
            session.close();
            verify(jda).shutdown();
            verify(jda).awaitShutdown(Duration.ofSeconds(5));
            verify(jda, never()).shutdownNow();
        }
    }

    @Test
    void givenSdkShutdownFailure_whenRetryingOwnedClose_thenRetryInsteadOfTreatingClientAsClosed() throws Exception {
        // given
        when(builder.build()).thenReturn(jda);
        when(jda.awaitShutdown(Duration.ofSeconds(5))).thenReturn(true);
        doThrow(new IllegalStateException("Test shutdown failed")).doNothing().when(jda).shutdown();
        try (var factory = mockStatic(JDABuilder.class)) {
            factory.when(() -> JDABuilder.createLight(anyString(), any(java.util.Collection.class))).thenReturn(builder);
            var session = transport.connect("test-token", "100", receiver);
            // when / then
            assertThatThrownBy(session::close).isInstanceOf(IllegalStateException.class);
            session.close();
            verify(jda, times(2)).shutdown();
            verify(jda).awaitShutdown(Duration.ofSeconds(5));
        }
    }

    @ParameterizedTest
    @CsvSource({"CONNECTED,CONNECTED", "WAITING_TO_RECONNECT,RECONNECTING", "ATTEMPTING_TO_RECONNECT,RECONNECTING",
            "SHUTDOWN,STOPPED", "FAILED_TO_LOGIN,STOPPED", "CONNECTING_TO_WEBSOCKET,CONNECTING"})
    void givenSdkConnectionState_whenReadingHealth_thenUseExistingSession(JDA.Status sdk, PickGatewayTransport.ConnectionState expected) {
        // given
        when(builder.build()).thenReturn(jda); when(jda.getStatus()).thenReturn(sdk);
        try (var factory = mockStatic(JDABuilder.class)) {
            factory.when(() -> JDABuilder.createLight(anyString(), any(java.util.Collection.class))).thenReturn(builder);
            var session = transport.connect("test-token", "100", receiver);
            // when / then
            assertThat(session).isNotNull();
            assertThat(session.state()).isEqualTo(expected);
            verify(builder, times(1)).build();
        }
    }

    @Test
    void givenRejectedTokenOrMissingUplink_whenConnecting_thenOnlyTheTokenIsFinal() {
        // given
        when(builder.build()).thenThrow(new net.dv8tion.jda.api.exceptions.InvalidTokenException()).thenThrow(new IllegalStateException("no uplink"));
        try (var factory = mockStatic(JDABuilder.class)) {
            factory.when(() -> JDABuilder.createLight(anyString(), any(java.util.Collection.class))).thenReturn(builder);
            // when / then
            assertThatThrownBy(() -> transport.connect("test-token", "100", receiver))
                    .isInstanceOf(PickGatewayTransport.NotRetryableException.class).hasMessage("Discord rejected the bot token");
            assertThatThrownBy(() -> transport.connect("test-token", "100", receiver))
                    .as("a missing uplink may pass").isNotInstanceOf(PickGatewayTransport.NotRetryableException.class);
        }
    }

    @Test
    void givenRecoveryOutboundDisabled_whenConnecting_thenRejectBeforeCreatingSdk() throws Exception {
        // given
        doThrow(new org.ctc.integration.ExternalIntegrationDisabledException()).when(outbound).requireEnabled();
        try (var factory = mockStatic(JDABuilder.class)) {
            // when / then
            assertThatThrownBy(() -> transport.connect("test-token", "100", receiver))
                    .isInstanceOf(IllegalStateException.class).hasMessage("External integrations are disabled");
            factory.verifyNoInteractions();
        }
    }

    @ParameterizedTest
    @CsvSource({"ctc-picks:opaque,true", "ctc-incidents:opaque,false"})
    void givenPrivateComponent_whenForwarding_thenOnlyPicksReusesItsSource(String action, boolean reuse) {
        when(builder.build()).thenReturn(jda);
        try (var factory = mockStatic(JDABuilder.class)) {
            factory.when(() -> JDABuilder.createLight(anyString(), any(java.util.Collection.class))).thenReturn(builder);
            transport.connect("test-token", "100", receiver);
            var listener = ArgumentCaptor.forClass(Object.class);
            verify(builder).addEventListeners(listener.capture());
            var event = mock(ButtonInteractionEvent.class);
            var user = mock(User.class);
            when(user.getId()).thenReturn("300");
            when(event.getUser()).thenReturn(user);
            when(event.getTimeCreated()).thenReturn(OffsetDateTime.ofInstant(PickGatewayReplyTest.NOW, ZoneOffset.UTC));
            when(event.getComponentId()).thenReturn(action);
            var message = mock(net.dv8tion.jda.api.entities.Message.class);
            when(message.isEphemeral()).thenReturn(true);
            when(event.getMessage()).thenReturn(message);
            when(event.deferEdit()).thenReturn(mock(net.dv8tion.jda.api.requests.restaction.interactions.MessageEditCallbackAction.class));
            when(event.deferReply(true)).thenReturn(mock(net.dv8tion.jda.api.requests.restaction.interactions.ReplyCallbackAction.class));

            ((ListenerAdapter) listener.getValue()).onButtonInteraction(event);
            var forwarded = ArgumentCaptor.forClass(PickGatewayInteraction.class);
            verify(receiver).accept(forwarded.capture());
            forwarded.getValue().response().deferPrivate();

            verify(event, times(reuse ? 1 : 0)).deferEdit();
            verify(event, times(reuse ? 0 : 1)).deferReply(true);
        }
    }

    @Test
    void givenInteractionEvents_whenReceiving_thenMapCommandButtonSelectionAndModalWithoutRawToken() {
        // given
        when(builder.build()).thenReturn(jda);
        try (var factory = mockStatic(JDABuilder.class)) {
            factory.when(() -> JDABuilder.createLight(anyString(), any(java.util.Collection.class))).thenReturn(builder);
            transport.connect("test-token", "100", receiver);
            var captured = ArgumentCaptor.forClass(Object.class);
            verify(builder).addEventListeners(captured.capture());
            var listener = (ListenerAdapter) captured.getValue();
            var command = mock(SlashCommandInteractionEvent.class);
            var button = mock(ButtonInteractionEvent.class);
            var select = mock(StringSelectInteractionEvent.class);
            var modal = mock(ModalInteractionEvent.class);
            var guild = mock(Guild.class); when(guild.getId()).thenReturn("100");
            var user = mock(User.class); when(user.getId()).thenReturn("300");
            for (var interaction : List.of(command, button, select, modal)) {
                when(interaction.getId()).thenReturn("opaque-id"); when(interaction.getGuild()).thenReturn(guild);
                when(interaction.getChannelId()).thenReturn("200"); when(interaction.getUser()).thenReturn(user);
                when(interaction.getTimeCreated()).thenReturn(OffsetDateTime.ofInstant(PickGatewayReplyTest.NOW, ZoneOffset.UTC));
            }
            when(command.getName()).thenReturn("picks"); when(button.getComponentId()).thenReturn("ctc-picks:button");
            when(select.getComponentId()).thenReturn("ctc-picks:select"); when(select.getValues()).thenReturn(List.of("choice"));
            when(modal.getModalId()).thenReturn("ctc-picks:modal");
            var text = mock(ModalMapping.class); when(text.getCustomId()).thenReturn("notes");
            when(text.getType()).thenReturn(Component.Type.TEXT_INPUT); when(text.getAsString()).thenReturn("Test private notes");
            var options = mock(ModalMapping.class); when(options.getCustomId()).thenReturn("weather");
            when(options.getType()).thenReturn(Component.Type.STRING_SELECT); when(options.getAsStringList()).thenReturn(List.of("dry"));
            when(modal.getValues()).thenReturn(List.of(text, options));
            // when
            listener.onSlashCommandInteraction(command); listener.onButtonInteraction(button);
            listener.onStringSelectInteraction(select); listener.onModalInteraction(modal);
            // then
            var mapped = ArgumentCaptor.forClass(PickGatewayInteraction.class);
            verify(receiver, times(4)).accept(mapped.capture());
            assertThat(mapped.getAllValues()).extracting(PickGatewayInteraction::kind).containsExactly(
                    PickGatewayInteraction.Kind.COMMAND, PickGatewayInteraction.Kind.BUTTON,
                    PickGatewayInteraction.Kind.SELECT, PickGatewayInteraction.Kind.MODAL);
            var last = mapped.getValue();
            assertThat(last.guildId()).isEqualTo("100"); assertThat(last.channelId()).isEqualTo("200");
            assertThat(last.userId()).isEqualTo("300"); assertThat(last.createdAt()).isEqualTo(PickGatewayReplyTest.NOW);
            assertThat(last.values()).isEqualTo(Map.of("notes", List.of("Test private notes"), "weather", List.of("dry")));
            assertThat(mapped.getAllValues().get(2).values()).isEqualTo(Map.of("selection", List.of("choice")));
            assertThat(last.toString()).doesNotContain("test-token", "Test private notes");
            for (var interaction : List.of(command, button, select, modal)) verify(interaction, never()).getToken();
        }
    }

    @Test
    void givenStatsCommandAndAutocomplete_whenReceiving_thenForwardSubcommandOptionsFocusAndChoices() {
        // given
        when(builder.build()).thenReturn(jda);
        try (var factory = mockStatic(JDABuilder.class)) {
            factory.when(() -> JDABuilder.createLight(anyString(), any(java.util.Collection.class))).thenReturn(builder);
            transport.connect("test-token", "100", receiver);
            var captured = ArgumentCaptor.forClass(Object.class);
            verify(builder).addEventListeners(captured.capture());
            var listener = (ListenerAdapter) captured.getValue();
            var guild = mock(Guild.class); when(guild.getId()).thenReturn("100");
            var user = mock(User.class); when(user.getId()).thenReturn("300"); when(user.getEffectiveName()).thenReturn("Test Member");
            var name = mock(net.dv8tion.jda.api.interactions.commands.OptionMapping.class);
            when(name.getName()).thenReturn("name"); when(name.getAsString()).thenReturn("Test_Driver");
            var command = mock(SlashCommandInteractionEvent.class);
            var autocomplete = mock(net.dv8tion.jda.api.events.interaction.command.CommandAutoCompleteInteractionEvent.class);
            when(command.getId()).thenReturn("1"); when(command.getGuild()).thenReturn(guild); when(command.getChannelId()).thenReturn("200");
            when(command.getUser()).thenReturn(user); when(command.getTimeCreated()).thenReturn(OffsetDateTime.ofInstant(PickGatewayReplyTest.NOW, ZoneOffset.UTC));
            when(command.getName()).thenReturn("stats"); when(command.getSubcommandName()).thenReturn("driver"); when(command.getOptions()).thenReturn(List.of(name));
            when(autocomplete.getId()).thenReturn("2"); when(autocomplete.getGuild()).thenReturn(guild); when(autocomplete.getChannelId()).thenReturn("200");
            when(autocomplete.getUser()).thenReturn(user); when(autocomplete.getTimeCreated()).thenReturn(OffsetDateTime.ofInstant(PickGatewayReplyTest.NOW, ZoneOffset.UTC));
            when(autocomplete.getName()).thenReturn("stats"); when(autocomplete.getSubcommandName()).thenReturn("team"); when(autocomplete.getOptions()).thenReturn(List.of(name));
            var focused = new net.dv8tion.jda.api.interactions.AutoCompleteQuery(name);
            when(autocomplete.getFocusedOption()).thenReturn(focused);
            var choices = mock(net.dv8tion.jda.api.requests.restaction.interactions.AutoCompleteCallbackAction.class);
            when(autocomplete.replyChoices(org.mockito.ArgumentMatchers.<java.util.Collection<net.dv8tion.jda.api.interactions.commands.Command.Choice>>any())).thenReturn(choices);
            // when
            listener.onSlashCommandInteraction(command);
            listener.onCommandAutoCompleteInteraction(autocomplete);
            // then
            var mapped = ArgumentCaptor.forClass(PickGatewayInteraction.class);
            verify(receiver, times(2)).accept(mapped.capture());
            var slash = mapped.getAllValues().getFirst();
            assertThat(slash.subcommand()).isEqualTo("driver");
            assertThat(slash.option("name")).isEqualTo("Test_Driver");
            assertThat(slash.userName()).isEqualTo("Test Member");
            var typed = mapped.getValue();
            assertThat(typed.kind()).isEqualTo(PickGatewayInteraction.Kind.AUTOCOMPLETE);
            assertThat(typed.subcommand()).isEqualTo("team");
            assertThat(typed.focused()).isEqualTo("name");
            typed.response().replyChoices(List.of(new PickGatewayModal.Option("Test Driver", "uuid-1")));
            var sent = ArgumentCaptor.forClass(java.util.Collection.class);
            verify(autocomplete).replyChoices(sent.capture());
            assertThat(sent.getValue()).extracting("name", "asString").containsExactly(org.assertj.core.groups.Tuple.tuple("Test Driver", "uuid-1"));
            verify(choices).queue(any(), any());
        }
    }
}
