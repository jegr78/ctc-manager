package org.ctc.racecast.api;

/** A widget racecast can place in a scene; {@code form} is {@code score} or {@code table}. */
public record Widget(String id, String title, String form, WidgetValue sample) { }
