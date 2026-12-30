package org.ctc.sitegen.model;

/** A logo below the site root; {@code outlined} when it needs a light outline to be seen on the dark cards. */
public record SiteLogo(String path, boolean outlined) { }
