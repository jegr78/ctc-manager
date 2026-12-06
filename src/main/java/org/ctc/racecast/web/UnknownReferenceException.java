package org.ctc.racecast.web;

/** The reference or race names nothing racecast can broadcast. */
public class UnknownReferenceException extends RuntimeException {

    public UnknownReferenceException() {
        super("unknown reference");
    }
}
