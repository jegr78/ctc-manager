package org.ctc.discord.picks;

import java.util.List;
import java.util.TreeMap;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

public record PickGatewayMessage(String content, List<Button> buttons, Selection selection, Embed embed, Image image) {
    public PickGatewayMessage(String content, List<Button> buttons, Selection selection, Embed embed) { this(content, buttons, selection, embed, null); }
    public PickGatewayMessage(String content, List<Button> buttons, Selection selection) { this(content, buttons, selection, null); }
    public PickGatewayMessage {
        buttons = List.copyOf(buttons);
        if (content == null) content = "";
        if (image != null && embed == null) throw new IllegalArgumentException("An image belongs to an embed");
        var rows = buttonRows(buttons);
        if ((content.isEmpty() && embed == null) || content.length() > 2000 || rows.size() + (selection == null ? 0 : 1) > 5
                || rows.stream().anyMatch(row -> row.size() > 5)) {
            throw new IllegalArgumentException("Private message exceeds Discord limits");
        }
    }
    @Override public String toString() { return "PickGatewayMessage[private]"; }
    /** The buttons by their row, at most five in each. */
    public List<List<Button>> buttonRows() { return buttonRows(buttons); }
    private static List<List<Button>> buttonRows(List<Button> buttons) {
        return List.copyOf(buttons.stream().collect(Collectors.groupingBy(Button::row, TreeMap::new, Collectors.toList())).values());
    }
    public record Button(String id, String label, int row) {
        public Button(String id, String label) { this(id, label, 0); }
    }
    public record Selection(String id, String placeholder, List<PickGatewayModal.Option> options, int minValues, int maxValues) {
        public Selection(String id, String placeholder, List<PickGatewayModal.Option> options) { this(id, placeholder, options, 1, 1); }
        public Selection {
            options = List.copyOf(options);
            if (options.isEmpty() || options.size() > 25) throw new IllegalArgumentException("Select requires 1 to 25 choices");
            if (minValues < 0 || maxValues < 1 || minValues > maxValues || maxValues > options.size()) {
                throw new IllegalArgumentException("Select value range exceeds its choices");
            }
        }
    }
    /** A Discord embed; {@code url} links the title and may be null. */
    public record Embed(String title, String url, String description, List<Field> fields, String footer) {
        public Embed {
            fields = List.copyOf(fields);
            int total = length(title) + length(description) + length(footer)
                    + fields.stream().mapToInt(field -> field.name().length() + field.value().length()).sum();
            if (title == null || title.isEmpty() || title.length() > 256 || length(description) > 4096 || length(footer) > 2048
                    || fields.size() > 25 || total > 6000) {
                throw new IllegalArgumentException("Embed exceeds Discord limits");
            }
        }
        private static int length(String text) { return text == null ? 0 : text.length(); }
    }
    /** A PNG shown in the embed. */
    public record Image(String name, byte[] bytes) {
        public static final int MAX_BYTES = 8 * 1024 * 1024;
        private static final Pattern NAME = Pattern.compile("[a-z-]{1,40}\\.png");
        public Image {
            if (!NAME.matcher(name).matches() || bytes.length == 0 || bytes.length > MAX_BYTES) {
                throw new IllegalArgumentException("Image exceeds the limits");
            }
            bytes = bytes.clone();
        }
        @Override public byte[] bytes() { return bytes.clone(); }
    }
    public record Field(String name, String value, boolean inline) {
        public Field {
            if (name == null || name.isEmpty() || name.length() > 256 || value == null || value.isEmpty() || value.length() > 1024) {
                throw new IllegalArgumentException("Embed field exceeds Discord limits");
            }
        }
    }
}
