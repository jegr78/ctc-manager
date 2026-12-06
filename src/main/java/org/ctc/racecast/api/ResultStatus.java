package org.ctc.racecast.api;

import com.fasterxml.jackson.annotation.JsonInclude;

/** Answer to both result calls; {@code status} is {@code stored} or {@code pending}. */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record ResultStatus(int v, String status, String message, String link) {

    public ResultStatus withLink(String absolute) {
        return new ResultStatus(v, status, message, absolute);
    }
}
