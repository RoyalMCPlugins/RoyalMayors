package com.mystipixel.royalmayors.election;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;

/**
 * Election timing on the configured zone's wall clock. Whole-day lengths step by calendar days, so a
 * daylight saving change never moves the closing hour. Stored election rows are the truth: this class only
 * says when the next election that has no row yet should run.
 */
public final class Calendar {

    private final ZoneId zone;
    private final LocalDateTime anchor;
    private final Duration cycle;
    private final Duration electionLength;
    private final Duration firstElectionMin;

    public Calendar(ZoneId zone, LocalDateTime anchor, Duration cycle, Duration electionLength, Duration firstElectionMin) {
        this.zone = zone;
        this.anchor = anchor;
        this.cycle = cycle;
        // voting can never be longer than the cycle, or two elections would overlap
        this.electionLength = electionLength.compareTo(cycle) > 0 ? cycle : electionLength;
        this.firstElectionMin = firstElectionMin;
    }

    public ZoneId zone() {
        return zone;
    }

    public Duration cycle() {
        return cycle;
    }

    public Duration electionLength() {
        return electionLength;
    }

    /** One cycle after {@code close}, on the wall clock. */
    public Instant nextClose(Instant close) {
        return step(close.atZone(zone), 1).toInstant();
    }

    /** When the election that closes at {@code close} opens. */
    public Instant openFor(Instant close) {
        return minus(close.atZone(zone), electionLength).toInstant();
    }

    /**
     * Close time of the election after one that closed at {@code previousClose}: the next anchor-grid
     * boundary that is at least half a cycle after it and still ahead of {@code now}. An election ended early
     * or started by hand therefore does not move the calendar, and cycles whose close passed while the
     * server was down are skipped (the sitting term runs on).
     */
    public Instant upcomingClose(Instant previousClose, Instant now) {
        Instant afterPrevious = previousClose.plus(cycle.dividedBy(2));
        Instant target = afterPrevious.isAfter(now) ? afterPrevious : now;
        return gridAfter(target, false);
    }

    /** Close time of the first election on the calendar grid that opens after {@code time}. */
    public Instant slotOpeningAfter(Instant time) {
        Instant close = gridAfter(time, false);
        int guard = 0;
        while (openFor(close).isBefore(time) && guard++ < 1000) {
            close = step(close.atZone(zone), 1).toInstant();
        }
        return close;
    }

    /**
     * Close time for the very first election, when no election has ever run: the first anchor-grid
     * boundary at least the configured minimum away, so the calendar lines up with the anchor from then on.
     */
    public Instant firstClose(Instant now) {
        return gridAfter(now.plus(firstElectionMin), true);
    }

    /** The first grid boundary after {@code target} (or at it, when {@code inclusive}). */
    private Instant gridAfter(Instant target, boolean inclusive) {
        ZonedDateTime anchorTime = anchor.atZone(zone);
        long cycleSeconds = Math.max(1, cycle.toSeconds());
        long estimate = Math.floorDiv(Duration.between(anchorTime.toInstant(), target).toSeconds(), cycleSeconds) - 1;
        ZonedDateTime close = stepMany(anchorTime, estimate);
        int guard = 0;
        while (!close.toInstant().isBefore(target) && guard++ < 1000) {
            close = step(close, -1);
        }
        while (guard++ < 2000) {
            Instant at = close.toInstant();
            if (at.isAfter(target) || (inclusive && at.equals(target))) {
                break;
            }
            close = step(close, 1);
        }
        return close.toInstant();
    }

    private ZonedDateTime stepMany(ZonedDateTime time, long count) {
        if (wholeDays(cycle)) {
            return time.plusDays(count * cycle.toDays());
        }
        return time.plus(cycle.multipliedBy(count));
    }

    private ZonedDateTime step(ZonedDateTime time, int direction) {
        if (wholeDays(cycle)) {
            return time.plusDays(direction * cycle.toDays());
        }
        return direction > 0 ? time.plus(cycle) : time.minus(cycle);
    }

    private static ZonedDateTime minus(ZonedDateTime time, Duration length) {
        if (wholeDays(length)) {
            return time.minusDays(length.toDays());
        }
        return time.minus(length);
    }

    private static boolean wholeDays(Duration duration) {
        return duration.toSeconds() % 86400 == 0;
    }
}
