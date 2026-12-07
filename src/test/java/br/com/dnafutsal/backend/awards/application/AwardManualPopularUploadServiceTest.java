package br.com.dnafutsal.backend.awards.application;

import br.com.dnafutsal.backend.awards.api.AwardPopularContext;
import br.com.dnafutsal.backend.awards.domain.*;
import br.com.dnafutsal.backend.awards.infrastructure.*;
import br.com.dnafutsal.backend.common.BusinessException;
import br.com.dnafutsal.backend.config.AwardRegistrationProperties;
import br.com.dnafutsal.backend.identity.application.CurrentUserService;
import br.com.dnafutsal.backend.identity.domain.*;
import br.com.dnafutsal.backend.identity.infrastructure.UserAccountRepository;
import org.junit.jupiter.api.*;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.*;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class AwardManualPopularUploadServiceTest {
    private final UUID editionId = UUID.randomUUID(), adminId = UUID.randomUUID();
    private final Clock clock = Clock.fixed(Instant.parse("2026-11-28T12:00:00Z"), ZoneOffset.UTC);
    private final AwardManualPopularRegistrationService manual = mock(AwardManualPopularRegistrationService.class);
    private final AwardPreVoteEditionLockRepository locks = mock(AwardPreVoteEditionLockRepository.class);
    private final AwardRegistrationRepository registrations = mock(AwardRegistrationRepository.class);
    private final AwardRegistrationEntryRepository entries = mock(AwardRegistrationEntryRepository.class);
    private final CurrentUserService currentUser = mock(CurrentUserService.class);
    private final UserAccountRepository users = mock(UserAccountRepository.class);
    private final AwardRegistrationProperties properties = new AwardRegistrationProperties(
            null, Duration.ofMinutes(15), 1000L, 0, 0, 0, 0,
            null, null, null, null,
            null, null, null, null, null, null, null, null, null);
    private final OracleAwardVideoStorage storage = mock(OracleAwardVideoStorage.class);
    private final AwardVideoProcessingService processing = mock(AwardVideoProcessingService.class);
    private final AwardManualPopularUploadService service = new AwardManualPopularUploadService(manual, locks,
            registrations, entries, currentUser, users, properties, storage, processing, clock);
    private final AwardRegistrationGender gender = AwardRegistrationGender.MALE;
    private final AwardRegistrationContestCategory contest = AwardRegistrationContestCategory.BEAUTIFUL_GOAL;
    private final AwardPopularContext context = new AwardPopularContext(908, 3, 1, gender, contest);
    private final AwardRegistration registration = AwardRegistration.administrative(7, editionId, adminId,
            "Atleta", "@atleta", "atleta", 908, 3, "A1", 1, "Sub-7", "123", "Clube", gender);
    private final AwardRegistrationEntry entry = new AwardRegistrationEntry(registration.getId(), contest,
            AwardRegistrationMediaSource.UPLOAD, null);
    private final AwardManualPopularRegistrationService.Request request = new AwardManualPopularRegistrationService.Request(
            context, "Atleta", "@atleta", "123", null, true);

    @BeforeEach
    void setup() {
        registration.submit(clock.instant());
        var admin = mock(UserAccount.class);
        when(currentUser.userId()).thenReturn(adminId);
        when(users.findById(adminId)).thenReturn(Optional.of(admin));
        when(admin.getRole()).thenReturn(UserRole.ADMIN);
        when(admin.getStatus()).thenReturn(UserStatus.ACTIVE);
        when(locks.lockEdition(editionId)).thenReturn(Optional.of(mock(AwardEdition.class)));
        when(registrations.findById(registration.getId())).thenReturn(Optional.of(registration));
        when(entries.findByIdAndRegistrationId(entry.getId(), registration.getId())).thenReturn(Optional.of(entry));
        when(manual.registerUpload(editionId, request)).thenReturn(new AwardManualPopularRegistrationService.Result(
                registration.getId(), registration.getRegistrationNumber(), entry.getId()));
        when(storage.createWriteTicket(anyString(), anyString(), any(Instant.class))).thenReturn(
                new OracleAwardVideoStorage.WriteTicket("par", "https://example.org/upload", clock.instant().plusSeconds(900)));
        TransactionSynchronizationManager.initSynchronization();
    }

    @AfterEach
    void cleanup() { TransactionSynchronizationManager.clearSynchronization(); }

    private AwardManualPopularUploadService.Start start(long size) {
        return service.start(editionId, new AwardManualPopularUploadService.UploadRequest(request, size, "video/mp4"));
    }

    private UUID pendingAttempt() {
        UUID id = UUID.randomUUID();
        entry.beginUpload("tmp/award-registration/" + registration.getId() + "/" + entry.getId() + "/admin-" + id, "par");
        return id;
    }

    @Test
    void ticketRequiresNoRepresentativeAndKeepsEntryPendingUntilProcessing() {
        var result = start(100);
        assertNotNull(result.attemptId());
        assertEquals("https://example.org/upload", result.uploadUrl());
        assertEquals(AwardRegistrationMediaStatus.PENDING, entry.getMediaStatus());
        assertEquals(AwardRegistrationReviewStatus.PENDING_REVIEW, entry.getReviewStatus());
        verify(users, never()).findByEmail(anyString());
        verify(users, never()).findByIdForUpdate(any());
        verifyNoInteractions(processing);
    }

    @Test
    void sizeRejectedBeforeCreatingRegistrationOrTicket() {
        assertThrows(BusinessException.class, () -> start(1001));
        verifyNoInteractions(manual, storage, entries);
    }

    @Test
    void noNewTicketForReadyVideo() {
        entry.completeUpload("final.mp4", "video.mp4", 1000L, 720, 1280, 100L);
        var result = start(100);
        assertNull(result.uploadUrl());
        assertEquals(AwardRegistrationMediaStatus.READY, result.status().mediaStatus());
        verifyNoInteractions(storage);
    }

    @Test
    void cannotReplaceActivePublicUpload() {
        entry.beginUpload("tmp/award-registration/" + registration.getId() + "/" + entry.getId() + "/public-attempt", "public-par");
        assertThrows(BusinessException.class, () -> start(100));
        verifyNoInteractions(storage);
    }

    @Test
    void completesOnlyMatchingAttemptAndDispatchesAfterCommit() {
        UUID attempt = pendingAttempt();
        String object = entry.getPendingObjectName();
        when(storage.objectSize(object)).thenReturn(500L);
        assertThrows(BusinessException.class, () -> service.complete(editionId, registration.getId(), entry.getId(), UUID.randomUUID()));
        verifyNoInteractions(storage, processing);
        var status = service.complete(editionId, registration.getId(), entry.getId(), attempt);
        assertEquals(AwardRegistrationMediaStatus.PROCESSING, status.mediaStatus());
        assertEquals(AwardRegistrationReviewStatus.PENDING_REVIEW, status.reviewStatus());
        verify(storage).deletePar("par");
        verifyNoInteractions(processing);
        TransactionSynchronizationManager.getSynchronizations().forEach(TransactionSynchronization::afterCommit);
        verify(processing).processAsync(registration.getId(), entry.getId(), object);
    }

    @Test
    void rejectsOversizedStoredObjectBeforeWorker() {
        UUID attempt = pendingAttempt();
        when(storage.objectSize(entry.getPendingObjectName())).thenReturn(1001L);
        assertThrows(BusinessException.class, () -> service.complete(editionId, registration.getId(), entry.getId(), attempt));
        assertEquals(AwardRegistrationMediaStatus.PENDING, entry.getMediaStatus());
        verifyNoInteractions(processing);
    }

    @Test
    void completeRechecksPublishedContext() {
        UUID attempt = pendingAttempt();
        when(manual.blockerForWrite(editionId, context)).thenReturn("Votação programada");
        assertThrows(BusinessException.class, () -> service.complete(editionId, registration.getId(), entry.getId(), attempt));
        verifyNoInteractions(storage, processing);
    }

    @Test
    void rejectsOtherEdition() {
        UUID attempt = pendingAttempt();
        assertThrows(BusinessException.class, () -> service.complete(UUID.randomUUID(), registration.getId(), entry.getId(), attempt));
        verifyNoInteractions(storage, processing);
    }
}
