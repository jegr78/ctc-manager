package org.ctc.discord.picks;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import org.ctc.discord.picks.PickGatewayMessage.Embed;
import org.ctc.discord.picks.PickGatewayMessage.Image;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class PickGatewayMessageTest {
    private static final Embed EMBED = new Embed("Test driver", null, "Alltime", List.of(), null);

    @Test
    void givenImageWithoutEmbed_whenCreating_thenRefuse() {
        // given
        var image = new Image("driver-card.png", new byte[]{1});
        // when / then
        assertThatThrownBy(() -> new PickGatewayMessage("text", List.of(), null, null, image)).isInstanceOf(IllegalArgumentException.class);
        assertThat(new PickGatewayMessage("", List.of(), null, EMBED, image).image()).isEqualTo(image);
    }

    @Test
    void givenImageOutsideTheLimits_whenCreating_thenRefuse() {
        assertThatThrownBy(() -> new Image("driver-card.png", new byte[Image.MAX_BYTES + 1])).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Image("driver-card.png", new byte[0])).isInstanceOf(IllegalArgumentException.class);
        assertThat(new Image("driver-card.png", new byte[Image.MAX_BYTES]).bytes()).hasSize(Image.MAX_BYTES);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "../card.png", "Card.png", "card.jpg", "card.png\n"})
    void givenUnsafeImageName_whenCreating_thenRefuse(String name) {
        assertThatThrownBy(() -> new Image(name, new byte[]{1})).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void givenImage_whenCallersChangeTheirArrays_thenTheMessageKeepsTheBytes() {
        // given
        byte[] source = {1, 2, 3};
        var image = new Image("driver-card.png", source);
        // when
        source[0] = 9;
        image.bytes()[1] = 9;
        // then
        assertThat(image.bytes()).containsExactly(1, 2, 3);
    }
}
