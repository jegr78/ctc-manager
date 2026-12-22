package org.ctc.dataimport;

import lombok.extern.slf4j.Slf4j;
import org.ctc.dataimport.exception.AuthGoogleApiException;
import org.ctc.dataimport.exception.DisabledGoogleApiException;
import org.ctc.dataimport.exception.GoogleApiException;
import org.ctc.dataimport.exception.NotFoundGoogleApiException;
import org.ctc.dataimport.exception.PermissionGoogleApiException;
import org.ctc.dataimport.exception.TransientGoogleApiException;

/** The message and category an import page shows when Google Sheets cannot be read. */
@Slf4j
public record GoogleSheetError(String message, String category) {

    /** Logs the failure with its stack trace; {@code action} names the step for the log. */
    public static GoogleSheetError of(GoogleApiException failure, String action) {
        var error = switch (failure) {
            case AuthGoogleApiException _ -> new GoogleSheetError("Authentication problem — re-link Google account", "AUTH");
            case NotFoundGoogleApiException _ -> new GoogleSheetError("Sheet not found — check ID", "NOT_FOUND");
            case PermissionGoogleApiException _ -> new GoogleSheetError("Access denied — share the sheet with the service account", "PERMISSION");
            case TransientGoogleApiException _, DisabledGoogleApiException _ -> new GoogleSheetError("Connection problem — retry", "TRANSIENT");
        };
        if (failure instanceof TransientGoogleApiException) log.warn("Transient Google Sheets failure during {}", action, failure);
        else log.error("Google Sheets failure during {}: {}", action, error.category(), failure);
        return error;
    }
}
