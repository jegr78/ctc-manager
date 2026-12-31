package org.ctc.discord.picks;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.List;
import java.util.function.Consumer;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import net.dv8tion.jda.api.EmbedBuilder;
import net.dv8tion.jda.api.components.label.Label;
import net.dv8tion.jda.api.entities.MessageEmbed;
import net.dv8tion.jda.api.components.actionrow.ActionRow;
import net.dv8tion.jda.api.components.buttons.Button;
import net.dv8tion.jda.api.interactions.InteractionHook;
import net.dv8tion.jda.api.components.selections.StringSelectMenu;
import net.dv8tion.jda.api.components.selections.SelectOption;
import net.dv8tion.jda.api.components.textinput.TextInput;
import net.dv8tion.jda.api.components.textinput.TextInputStyle;
import net.dv8tion.jda.api.interactions.callbacks.IReplyCallback;
import net.dv8tion.jda.api.interactions.callbacks.IMessageEditCallback;
import net.dv8tion.jda.api.entities.Message;
import net.dv8tion.jda.api.events.interaction.ModalInteractionEvent;
import net.dv8tion.jda.api.exceptions.ErrorResponseException;
import net.dv8tion.jda.api.events.interaction.component.GenericComponentInteractionCreateEvent;
import net.dv8tion.jda.api.interactions.callbacks.IModalCallback;
import net.dv8tion.jda.api.modals.Modal;
import net.dv8tion.jda.api.requests.restaction.WebhookMessageCreateAction;
import net.dv8tion.jda.api.utils.FileUpload;

@Slf4j
@RequiredArgsConstructor
public class JdaPickGatewayResponse implements PickGatewayResponse {
    private final IReplyCallback callback;
    private final boolean reusePrivateMessage;

    public JdaPickGatewayResponse(IReplyCallback callback) {
        this(callback, false);
    }

    @Override
    public CompletionStage<Continuation> deferPrivate() {
        var result = new CompletableFuture<Continuation>();
        boolean editsSource = reusePrivateMessage && privateSource() && callback instanceof IMessageEditCallback;
        Consumer<InteractionHook> accepted = hook -> {
            hook.setEphemeral(true);
            var first = new AtomicBoolean(true);
            result.complete(new Continuation() {
                @Override public void replyPrivate(String message) {
                    if (reusePrivateMessage && first.getAndSet(false)) {
                        hook.editOriginal(message).setComponents(List.of()).setAllowedMentions(List.of()).queue(sent -> { }, failure -> { });
                    } else {
                        hook.sendMessage(message).setEphemeral(true).setAllowedMentions(List.of()).queue(sent -> { }, failure -> { });
                    }
                }
                @Override public void notice(String message) {
                    if (editsSource) {
                        hook.sendMessage(message).setEphemeral(true).setAllowedMentions(List.of()).queue(sent -> { }, failure -> { });
                    } else {
                        replyPrivate(message);
                    }
                }
                @Override public void replyPrivate(PickGatewayMessage message) {
                    sendInteractive(hook, message, reusePrivateMessage && first.getAndSet(false));
                }
                @Override public void postVisible(PickGatewayMessage message) {
                    sendVisible(hook, message);
                }
            });
        };
        Consumer<Throwable> rejected = failure -> result.completeExceptionally(new IllegalStateException("Private acknowledgement failed"));
        if (editsSource && callback instanceof IMessageEditCallback editable) {
            editable.deferEdit().queue(accepted, rejected);
        } else {
            callback.deferReply(true).queue(accepted, rejected);
        }
        return result;
    }

    private static void sendVisible(InteractionHook hook, PickGatewayMessage message) {
        var rows = buttonRows(message);
        if (message.embed() != null) {
            sendEmbed(hook, message, false, rows);
        } else {
            hook.sendMessage(message.content()).setEphemeral(false).setAllowedMentions(List.of()).setComponents(rows).queue(sent -> { }, failure -> { });
        }
    }

    /** Repeats an answer without its picture only when Discord certainly rejected it, so nothing is posted twice. */
    private static void sendEmbed(InteractionHook hook, PickGatewayMessage message, boolean ephemeral, List<ActionRow> rows) {
        var send = embedded(hook, message).setEphemeral(ephemeral).setAllowedMentions(List.of()).setComponents(rows);
        if (!message.content().isEmpty()) send.setContent(message.content());
        send.queue(sent -> { }, failure -> {
            boolean rejected = failure instanceof ErrorResponseException answer && !answer.isServerError();
            log.warn("Discord did not take an answer {} a picture: {} {}", message.image() == null ? "without" : "with",
                    failure.getClass().getSimpleName(), failure instanceof ErrorResponseException answer ? answer.getErrorCode() : "");
            if (rejected && message.image() != null) {
                sendEmbed(hook, new PickGatewayMessage(message.content(), message.buttons(), message.selection(), message.embed()), ephemeral, rows);
            }
        });
    }

    private static WebhookMessageCreateAction<Message> embedded(InteractionHook hook, PickGatewayMessage message) {
        var image = message.image();
        if (image == null) return hook.sendMessageEmbeds(embed(message.embed(), null));
        return hook.sendMessageEmbeds(embed(message.embed(), "attachment://" + image.name())).addFiles(FileUpload.fromData(image.bytes(), image.name()));
    }

    private static List<ActionRow> buttonRows(PickGatewayMessage message) {
        return message.buttonRows().stream()
                .map(row -> ActionRow.of(row.stream().map(button -> Button.secondary(button.id(), button.label())).toList())).toList();
    }

    private boolean privateSource() {
        Message source = switch (callback) {
            case GenericComponentInteractionCreateEvent event -> event.getMessage();
            case ModalInteractionEvent event -> event.getMessage();
            default -> null;
        };
        return source != null && source.isEphemeral();
    }

    private static void sendInteractive(InteractionHook hook, PickGatewayMessage message, boolean edit) {
        var rows = new java.util.ArrayList<ActionRow>();
        if (message.selection() != null) {
            var select = StringSelectMenu.create(message.selection().id()).setPlaceholder(message.selection().placeholder())
                    .setRequiredRange(message.selection().minValues(), message.selection().maxValues());
            for (var option : message.selection().options()) {
                select.addOptions(SelectOption.of(option.label(), option.value()).withDefault(option.defaultSelected()).withDescription(option.description()));
            }
            rows.add(ActionRow.of(select.build()));
        }
        rows.addAll(buttonRows(message));
        if (message.embed() != null) {
            sendEmbed(hook, message, true, rows);
        } else if (edit) {
            hook.editOriginal(message.content()).setComponents(rows).setAllowedMentions(List.of()).queue(sent -> { }, failure -> { });
        } else {
            hook.sendMessage(message.content()).setEphemeral(true).setAllowedMentions(List.of()).setComponents(rows).queue(sent -> { }, failure -> { });
        }
    }

    private static MessageEmbed embed(PickGatewayMessage.Embed source, String imageUrl) {
        var builder = new EmbedBuilder().setImage(imageUrl).setTitle(source.title(), source.url()).setDescription(source.description());
        source.fields().forEach(field -> builder.addField(field.name(), field.value(), field.inline()));
        if (source.footer() != null) builder.setFooter(source.footer());
        return builder.build();
    }

    @Override
    public void replyPrivate(String message) {
        callback.reply(message).setEphemeral(true).setAllowedMentions(List.of()).queue(sent -> { }, failure -> { });
    }

    @Override
    public void openModal(PickGatewayModal modal) {
        if (!(callback instanceof IModalCallback supported)) {
            throw new IllegalStateException("This interaction cannot open a modal");
        }
        var builder = Modal.create(modal.id(), modal.title());
        for (var field : modal.fields()) {
            switch (field) {
                case PickGatewayModal.Text text -> {
                    var input = TextInput.create(text.id(), text.paragraph() ? TextInputStyle.PARAGRAPH : TextInputStyle.SHORT)
                            .setRequired(text.required()).setRequiredRange(text.minLength(), text.maxLength());
                    if (text.value() != null && !text.value().isEmpty()) input.setValue(text.value());
                    builder.addComponents(Label.of(text.label(), input.build()));
                }
                case PickGatewayModal.Selection selection -> {
                    var input = StringSelectMenu.create(selection.id()).setRequiredRange(selection.minValues(), selection.maxValues())
                            .setRequired(selection.minValues() > 0);
                    for (var option : selection.options()) {
                        input.addOptions(SelectOption.of(option.label(), option.value()).withDefault(option.defaultSelected()).withDescription(option.description()));
                    }
                    builder.addComponents(Label.of(selection.label(), input.build()));
                }
            }
        }
        supported.replyModal(builder.build()).queue(sent -> { }, failure -> { });
    }
}
