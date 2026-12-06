package org.ctc.racecast.api;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;

/** Answer to both result calls; {@code status} is {@code stored} or {@code pending}, {@code graphic_url} once rendered. */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record ResultStatus(int v, String status, String message, String link,
                           @JsonProperty("graphic_url") String graphicUrl) {

    public ResultStatus(int v, String status, String message, String link) {
        this(v, status, message, link, null);
    }

    public ResultStatus withLink(String absolute) {
        return new ResultStatus(v, status, message, absolute, graphicUrl);
    }

    public ResultStatus withGraphicUrl(String url) {
        return new ResultStatus(v, status, message, link, url);
    }
}
