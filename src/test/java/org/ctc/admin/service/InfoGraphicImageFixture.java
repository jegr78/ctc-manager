package org.ctc.admin.service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.ctc.domain.model.InfoGraphic;

/** Stores a PNG where the image service looks for the graphic's current content, so tests need no browser. */
public final class InfoGraphicImageFixture {

    private InfoGraphicImageFixture() { }

    public static Path store(InfoGraphicImageService images, InfoGraphic graphic, byte[] png) throws IOException {
        Path target = images.target(graphic);
        Files.createDirectories(target.getParent());
        Files.write(target, png);
        return target;
    }
}
