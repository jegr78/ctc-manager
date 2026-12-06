package org.ctc.racecast;

/** A racecast body that breaks the contract; the message names the broken field. */
public class InvalidRacecastRequestException extends RuntimeException {

    public InvalidRacecastRequestException(String message) {
        super(message);
    }
}
