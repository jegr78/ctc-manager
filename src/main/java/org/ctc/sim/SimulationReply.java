package org.ctc.sim;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonSubTypes;
import com.fasterxml.jackson.annotation.JsonTypeInfo;
import java.util.List;
import org.ctc.discord.picks.PickGatewayMessage;
import org.ctc.discord.picks.PickGatewayModal;

/** The first answer to a simulated interaction, as the Discord stand-in shows it. */
@JsonTypeInfo(use = JsonTypeInfo.Id.NAME, property = "type")
@JsonSubTypes({
        @JsonSubTypes.Type(value = SimulationReply.Deferred.class, name = "deferred"),
        @JsonSubTypes.Type(value = SimulationReply.Private.class, name = "private"),
        @JsonSubTypes.Type(value = SimulationReply.Modal.class, name = "modal"),
        @JsonSubTypes.Type(value = SimulationReply.Choices.class, name = "choices"),
        @JsonSubTypes.Type(value = SimulationReply.Failed.class, name = "failed")})
public sealed interface SimulationReply {

    record Deferred() implements SimulationReply { }

    /** Nobody acknowledged the interaction within Discord's three seconds. */
    record Failed() implements SimulationReply { }

    record Private(PickGatewayMessage message) implements SimulationReply { }

    record Modal(String id, String title, List<ModalField> fields) implements SimulationReply {
        public Modal {
            fields = List.copyOf(fields);
        }

        static Modal of(PickGatewayModal modal) {
            return new Modal(modal.id(), modal.title(), modal.fields().stream().map(ModalField::of).toList());
        }
    }

    record Choices(List<PickGatewayModal.Option> choices) implements SimulationReply {
        public Choices {
            choices = List.copyOf(choices);
        }
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record ModalField(String type, String id, String label, Boolean paragraph, String value, Integer minLength,
                      Integer maxLength, Boolean required, List<PickGatewayModal.Option> options, Integer minValues,
                      Integer maxValues) {
        public ModalField {
            options = options == null ? null : List.copyOf(options);
        }

        static ModalField of(PickGatewayModal.Field field) {
            return switch (field) {
                case PickGatewayModal.Text text -> new ModalField("text", text.id(), text.label(), text.paragraph(),
                        text.value(), text.minLength(), text.maxLength(), text.required(), null, null, null);
                case PickGatewayModal.Selection select -> new ModalField("select", select.id(), select.label(), null,
                        null, null, null, null, select.options(), select.minValues(), select.maxValues());
            };
        }
    }
}
