package br.com.dnafutsal.backend.awards.domain;

import br.com.dnafutsal.backend.awards.api.AwardPopularContext;
import org.junit.jupiter.api.Test;
import java.time.Instant;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;

class AwardPopularContextWindowTest {
    @Test
    void pausedWindowRemainsPausedAfterDeadlineAndCanBeExtended() {
        var context = new AwardPopularContext(1,2,3,AwardRegistrationGender.MALE,
                AwardRegistrationContestCategory.BEAUTIFUL_GOAL);
        Instant now = Instant.parse("2026-11-10T12:00:00Z");
        var window = new AwardPopularContextWindow(UUID.randomUUID(),context,now.minusSeconds(1),now.plusSeconds(60));
        window.pause(now);
        assertFalse(window.isOpen(now));
        assertEquals("PAUSED",window.statusAt(now.plusSeconds(100)));
        assertThrows(IllegalArgumentException.class, () -> window.resume(now.plusSeconds(100), now.plusSeconds(60)));
        window.resume(now.plusSeconds(100),now.plusSeconds(200));
        assertTrue(window.isOpen(now.plusSeconds(100)));
        assertEquals(now.plusSeconds(200),window.getClosesAt());
    }

    @Test
    void resumeKeepingExpiredEndClosesWithoutChangingDates() {
        var context = new AwardPopularContext(1,2,3,AwardRegistrationGender.MALE,
                AwardRegistrationContestCategory.BEST_SAVE);
        Instant now = Instant.parse("2026-11-10T12:00:00Z");
        var window = new AwardPopularContextWindow(UUID.randomUUID(),context,now.minusSeconds(1),now.plusSeconds(60));
        window.pause(now);
        window.resume(now.plusSeconds(100),null);
        assertEquals("CLOSED",window.statusAt(now.plusSeconds(100)));
        assertEquals(now.plusSeconds(60),window.getClosesAt());
        assertThrows(IllegalStateException.class, () -> window.pause(now.plusSeconds(100)));
    }

    @Test
    void differentCategoriesCanHaveIndependentSchedules() {
        UUID edition = UUID.randomUUID();
        var goal = new AwardPopularContext(1, 2, 3, AwardRegistrationGender.MALE,
                AwardRegistrationContestCategory.BEAUTIFUL_GOAL);
        var save = new AwardPopularContext(1, 2, 3, AwardRegistrationGender.MALE,
                AwardRegistrationContestCategory.BEST_SAVE);
        Instant now = Instant.parse("2026-11-10T12:00:00Z");
        var open = new AwardPopularContextWindow(edition, goal,
                now.minusSeconds(5), now.plusSeconds(1800));
        var upcoming = new AwardPopularContextWindow(edition, save,
                now.plusSeconds(3600), now.plusSeconds(7200));
        assertEquals("OPEN", open.statusAt(now));
        assertEquals("SCHEDULED", upcoming.statusAt(now));
        open.close(now);
        assertEquals("CLOSED", open.statusAt(now));
        assertEquals("SCHEDULED", upcoming.statusAt(now));
    }
}
