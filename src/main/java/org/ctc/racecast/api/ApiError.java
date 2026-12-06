package org.ctc.racecast.api;

/** The versioned error body racecast shows as the service's reason. */
public record ApiError(int v, String error) {

    public static ApiError of(String error) {
        return new ApiError(1, error);
    }
}
