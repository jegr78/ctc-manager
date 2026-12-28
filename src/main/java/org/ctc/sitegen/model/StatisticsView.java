package org.ctc.sitegen.model;

import java.util.List;

/**
 * Everything the statistics page prints. Addresses and pictures are relative to the site root, a {@code style} holds only
 * custom properties and a {@code tip} is the text of a tooltip.
 */
public record StatisticsView(List<SeasonLink> seasons, List<Figure> figures, List<Leader> leaders, Bars categories, Mix mix, Heat conditions,
                             Donut weather, Bars tyres, Bars countries, Bars manufacturers, List<Top> tops, List<Best> bests, Heat teams,
                             List<Listing> listings) {

    /** A race without any result leaves only the figures. */
    public boolean isEmpty() { return listings.isEmpty(); }

    public record SeasonLink(String url, String title, boolean current) { }

    /** {@code note} is null unless the value leaves races out. */
    public record Figure(String label, String value, String note) { }

    /** The most used car or track; {@code others} names the ones that share the first place, null for a single one. */
    public record Leader(String label, String name, String races, String others, List<Picture> pictures, boolean track) {
        /** The layout classes of the tile. */
        public String getCss() { return (track ? "st-logo" : "") + (pictures.isEmpty() ? " st-plain" : ""); }

        public boolean isShared() { return others != null; }
    }

    /** {@code alt} is empty when the name stands beside the picture. */
    public record Picture(String src, String alt) { }

    /** {@code more} counts the values left out, null when all are shown. */
    public record Bars(String title, String note, List<Bar> bars, String more) { }

    public record Bar(String name, int races, boolean top, String style, String tip) { }

    public record Mix(List<MixRow> rows, List<Key> keys) { }

    public record MixRow(String season, boolean other, List<Segment> segments, List<String> races) { }

    /** {@code share} is empty on a segment too narrow for its text. */
    public record Segment(String css, String style, String share, String tip) { }

    public record Key(String css, String label) { }

    public record Heat(String corner, String caption, String css, List<String> columns, List<HeatRow> rows) { }

    public record HeatRow(String name, List<Cell> cells) { }

    /** {@code value} is null in a cell without a share, {@code detail} in one without a second line. */
    public record Cell(String value, String detail, String css, String style, String tip) {
        public boolean isBlank() { return value == null && detail == null; }
    }

    public record Donut(int races, List<Slice> slices) { }

    /** {@code dash} and {@code offset} draw the slice on the ring. */
    public record Slice(String label, String css, int races, String share, String dash, String offset, String tip) { }

    /** {@code more} counts the drivers left out with the last figure, null without any. */
    public record Top(String title, String note, List<TopRow> rows, String more) { }

    public record TopRow(int rank, String name, String url, int value) { }

    public record Best(String category, Entry wins, Entry average, Entry team) { }

    /** {@code detail} is null when nobody qualifies and {@code names} says so. */
    public record Entry(String names, String detail) { }

    public record Listing(String id, String title, String placeholder, String unit, String column, String attribute, List<Item> items) { }

    public record Item(String name, String attribute, int races, String share, String wins, String search, List<RaceLink> links) { }

    public record RaceLink(String url, String label, String other) { }
}
