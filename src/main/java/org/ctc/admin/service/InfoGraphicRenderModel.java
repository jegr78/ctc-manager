package org.ctc.admin.service;

import java.util.List;
import org.ctc.domain.model.InfoGraphicContent;
import org.ctc.domain.service.InfoGraphicLayout;

/** Template variables of an info graphic; {@code bodyStyle} carries the fitted bullet font size. */
public record InfoGraphicRenderModel(String seasonYear, String titleLine1, String titleLine2, String footer,
                                     List<String> bullets, String bodyStyle) {

    public static InfoGraphicRenderModel of(int seasonYear, InfoGraphicContent content) {
        int size = InfoGraphicLayout.fontSize(content.bullets());
        return new InfoGraphicRenderModel(String.valueOf(seasonYear), content.titleLine1(), content.titleLine2(),
                content.footer(), content.bullets(), "font-size: " + size + "px");
    }
}
