package br.com.dnafutsal.backend.awards.domain;

import org.junit.jupiter.api.Test;
import java.time.Instant;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;

class AwardAdministrativeMediaRevalidationTest {
    private final UUID admin = UUID.randomUUID();
    private final Instant first = Instant.parse("2026-11-01T12:00:00Z");
    private final Instant second = first.plusSeconds(60);

    @Test
    void revalidationRequiresNewApprovalAndDoesNotChangeEntryIdentity() {
        var entry = new AwardRegistrationEntry(UUID.randomUUID(), AwardRegistrationContestCategory.BEST_SAVE,
                AwardRegistrationMediaSource.LINK, "https://example.com/old");
        UUID id = entry.getId();
        entry.approveReview(admin, first);
        entry.updateExternalUrl("https://example.com/new");
        assertThrows(IllegalStateException.class, () -> entry.markAdministrativeMediaRevalidation(second));
        entry.approveReview(admin, second);
        entry.markAdministrativeMediaRevalidation(second);
        assertEquals(id, entry.getId());
        assertEquals(second, entry.getReviewedAt());
        assertEquals(second, entry.getAdministrativeMediaRevalidatedAt());
        assertEquals(AwardRegistrationReviewStatus.APPROVED, entry.getReviewStatus());
    }

    @Test
    void ordinaryReviewResetClearsAdministrativeRevalidation() {
        var entry = new AwardRegistrationEntry(UUID.randomUUID(), AwardRegistrationContestCategory.BEST_SAVE,
                AwardRegistrationMediaSource.LINK, "https://example.com/old");
        entry.approveReview(admin, first);
        entry.markAdministrativeMediaRevalidation(first);
        entry.updateExternalUrl("https://example.com/new");
        assertNull(entry.getAdministrativeMediaRevalidatedAt());
        assertEquals(AwardRegistrationReviewStatus.PENDING_REVIEW, entry.getReviewStatus());
    }

    @Test
    void fileReplacementCanTransitionFromExternalLinkToApprovedUpload() {
        var entry = new AwardRegistrationEntry(UUID.randomUUID(), AwardRegistrationContestCategory.BEST_SAVE,
                AwardRegistrationMediaSource.LINK, "https://example.com/old");
        entry.approveReview(admin, first);
        entry.beginUpload(null, null);
        entry.completeUpload("new-object", "video.mp4", 1000L, 1280, 720, 1000L);
        entry.approveReview(admin, second);
        entry.markAdministrativeMediaRevalidation(second);
        assertEquals(AwardRegistrationMediaSource.UPLOAD, entry.getSourceType());
        assertEquals(AwardRegistrationMediaStatus.READY, entry.getMediaStatus());
        assertNull(entry.getExternalUrl());
        assertEquals("new-object", entry.getObjectName());
    }
}
