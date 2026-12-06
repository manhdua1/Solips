package com.pandora.coreservice.service;

import com.pandora.coreservice.entity.ShiftAssignment;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;

final class DailyAttendanceCalculator {
    private DailyAttendanceCalculator() {}

    record Totals(long worked, long late, long early, int absent, boolean missingOut) {
        Totals plus(Totals other) {
            return new Totals(worked + other.worked, late + other.late, early + other.early, absent + other.absent,
                    missingOut || other.missingOut);
        }
    }

    static Totals shift(ShiftAssignment shift, Iterable<Instant> scans, ZoneId zone, boolean holiday) {
        Instant first = null;
        Instant last = null;
        int count = 0;
        for (Instant scan : scans) {
            if (scan.isBefore(shift.getWindowStartUtc()) || scan.isAfter(shift.getWindowEndUtc())) {
                continue;
            }
            if (first == null || scan.isBefore(first)) {
                first = scan;
            }
            if (last == null || scan.isAfter(last)) {
                last = scan;
            }
            count++;
        }
        if (count == 0) {
            return new Totals(0, 0, 0, holiday ? 0 : 1, false);
        }
        var date = shift.getAssignmentDate();
        Instant start = date.atTime(shift.getSnapshotStartTime()).atZone(zone).toInstant();
        Instant end = date.atTime(shift.getSnapshotEndTime()).atZone(zone).toInstant();
        long late = outsideGrace(Duration.between(start, first), shift.getSnapshotGraceSeconds());
        if (count == 1) {
            return new Totals(0, late, 0, 0, true);
        }
        long early = outsideGrace(Duration.between(last, end), shift.getSnapshotGraceSeconds());
        return new Totals(Duration.between(first, last).toMinutes(), late, early, 0, false);
    }

    private static long outsideGrace(Duration duration, int graceSeconds) {
        return duration.compareTo(Duration.ofSeconds(graceSeconds)) > 0 ? duration.toMinutes() : 0;
    }
}