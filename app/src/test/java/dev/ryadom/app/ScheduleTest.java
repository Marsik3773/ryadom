package dev.ryadom.app;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;

import java.time.ZonedDateTime;
import java.util.Collections;
import java.util.List;
import org.junit.Test;

public final class ScheduleTest {
    @Test public void skipsOneOccurrenceAndKeepsWeekdaySchedule() {
        long monday = millis("2026-11-23T07:30:00+05:00[Asia/Yekaterinburg]");
        long tuesday = millis("2026-11-24T07:30:00+05:00[Asia/Yekaterinburg]");
        long wednesday = millis("2026-11-25T07:30:00+05:00[Asia/Yekaterinburg]");
        Schedule alarm = new Schedule("alarm", "Подъём", monday, 31, "Asia/Yekaterinburg", tuesday,
                true, "v1", "first", false, "both");
        assertEquals(monday, alarm.next(monday - 1));
        assertEquals(wednesday, alarm.next(monday));
        assertEquals(0, alarm.revision("alarm", "other", 0, false).next(monday));
    }

    @Test public void recurringAlarmKeepsWallTimeAcrossDaylightSavingChanges() {
        long saturday = millis("2026-03-28T07:30:00+01:00[Europe/Berlin]");
        long sunday = millis("2026-03-29T07:30:00+02:00[Europe/Berlin]");
        Schedule alarm = new Schedule("alarm", "Подъём", saturday, 127, "Europe/Berlin", 0,
                true, "v1", "first", false, "both");
        assertEquals(sunday, alarm.next(saturday));
        assertEquals(23 * 3_600_000L, sunday - saturday);
    }

    @Test public void oneTimeAlarmDoesNotRepeatAfterRinging() {
        Schedule alarm = new Schedule("alarm", "Поезд", 1000, 0, "UTC", 0,
                true, "v1", "first", false, "both");
        assertEquals(1000, alarm.next(999));
        assertEquals(0, alarm.next(1000));
    }

    @Test public void formatsParticipantOffsetsForTheAlarmDate() {
        long winter = millis("2026-01-15T07:30:00Z");
        long summer = millis("2026-07-15T07:30:00Z");
        assertEquals("UTC+3", Schedule.utcOffset(winter, "Europe/Moscow"));
        assertEquals("UTC+5:45", Schedule.utcOffset(winter, "Asia/Kathmandu"));
        assertEquals("UTC-3:30", Schedule.utcOffset(winter, "America/St_Johns"));
        assertEquals("UTC+1", Schedule.utcOffset(winter, "Europe/Berlin"));
        assertEquals("UTC+2", Schedule.utcOffset(summer, "Europe/Berlin"));
        assertEquals("UTC+0", Schedule.utcOffset(winter, "UTC"));
        assertEquals("—", Schedule.utcOffset(winter, ""));
    }

    @Test public void reusingTimeSelectsTheNextDateInsteadOfTheOldDate() {
        ZonedDateTime now=ZonedDateTime.parse("2026-11-19T18:00:00+05:00[Asia/Yekaterinburg]");
        assertEquals(now.toLocalDate(),Schedule.upcomingAt(now,java.time.LocalTime.of(19,0)).toLocalDate());
        assertEquals(now.toLocalDate().plusDays(1),Schedule.upcomingAt(now,java.time.LocalTime.of(7,30)).toLocalDate());
    }

    @Test public void presetRearmsAnExpiredOneTimeAlarmAtTheSameLocalTime() {
        long oldTime = millis("2026-11-23T07:30:00+05:00[Asia/Yekaterinburg]");
        long now = millis("2026-11-25T18:00:00+05:00[Asia/Yekaterinburg]");
        Schedule alarm = new Schedule("alarm", "Подъём", oldTime, 0, "Asia/Yekaterinburg", 0,
                true, "v1", "first", false, "both");
        assertFalse(alarm.activeAt(now));
        Schedule updated = alarm.withEnabled(true, "second", "both", now);
        assertEquals(alarm.id(), updated.id());
        assertEquals("Asia/Yekaterinburg", updated.zone());
        assertEquals(millis("2026-11-26T07:30:00+05:00[Asia/Yekaterinburg]"), updated.next(now));
    }

    @Test public void presetScopeResolvesAnOlderParticipantAlarm() {
        Schedule alarm = new Schedule("alarm", "Подъём", 1000, 0, "UTC", 0,
                true, "v1", "first", false, "other");
        assertEquals("second", AlarmPreset.targetOf(alarm, List.of("first", "second", "third")));
        assertEquals("", AlarmPreset.targetOf(alarm, List.of("first")));
    }

    @Test public void dismissingLocallySuppressesFutureOccurrencesWithoutChangingRevision() {
        Schedule alarm=new Schedule("alarm","Подъём",1000,127,"UTC",0,true,"v1","first",false,"both");
        Schedule dismissed=alarm.disabledLocally();
        assertEquals(0,dismissed.next(2000));
        assertEquals(alarm.version(),dismissed.version());
        assertTrue(alarm.next(2000)>0);
    }

    @Test public void deferredAlarmRingsOnlyForSecondParticipant() {
        Schedule alarm = new Schedule("alarm", "Для второго", 1000, 127, "UTC", 0,
                true, "v1", "first", false, "other");
        assertFalse(alarm.ringsFor("first"));
        assertTrue(alarm.ringsFor("second"));
        assertFalse(alarm.mineFor("first"));
        assertTrue(alarm.mineFor("second"));
        Schedule changedBySecond = alarm.revision("alarm", "second", 0, false);
        assertEquals("second", changedBySecond.target());
        assertFalse(changedBySecond.ringsFor("first"));
        Schedule own = new Schedule("own", "Мой", 1000, 127, "UTC", 0,
                true, "v1", "first", false, "first");
        assertTrue(own.ringsFor("first"));
        assertFalse(own.ringsFor("second"));
    }

    @Test public void checklistEditPreservesExistingChecksAndCopyResetsThem() {
        List<NoteItems.Item> initial = Collections.singletonList(new NoteItems.Item("coffee", "Кофе", true, 0));
        List<NoteItems.Item> edited = NoteItems.parse("Молоко\nКофе", initial, false);
        assertEquals("coffee", edited.get(1).id());
        assertTrue(edited.get(1).done());
        assertFalse(edited.get(0).done());
        NoteItems.Item copy = NoteItems.parse("Кофе", initial, true).get(0);
        assertNotEquals("coffee", copy.id());
        assertFalse(copy.done());
    }

    private static long millis(String time) { return ZonedDateTime.parse(time).toInstant().toEpochMilli(); }
}
