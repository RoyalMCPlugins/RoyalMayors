package com.mystipixel.royalmayors.election;

/** Outcome of one attempt to cast or change a ballot. */
public enum CastResult {
    NEW,
    CHANGED,
    SAME,
    CLOSED,
    PAUSED,
    NOT_CANDIDATE,
    LOCKED,
    TOO_NEW,
    LATE,
    ADDRESS_LIMIT,
    PERSON_LIMIT,
    VOIDED,
    ERROR;

    public boolean accepted() {
        return this == NEW || this == CHANGED;
    }
}
