package br.com.dnafutsal.backend.awards.application;

import br.com.dnafutsal.backend.awards.api.AwardPopularContext;
import br.com.dnafutsal.backend.awards.domain.*;
import br.com.dnafutsal.backend.awards.infrastructure.*;
import br.com.dnafutsal.backend.common.BusinessException;
import br.com.dnafutsal.backend.identity.application.CurrentUserService;
import br.com.dnafutsal.backend.identity.domain.*;
import br.com.dnafutsal.backend.identity.infrastructure.UserAccountRepository;
import br.com.dnafutsal.backend.sports.application.SportsCatalogService;
import br.com.dnafutsal.backend.sports.domain.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class AwardManualPopularRegistrationServiceTest {
    private final UUID editionId = UUID.randomUUID();
    private final UUID adminId = UUID.randomUUID();
    private final UUID ownerId = UUID.randomUUID();
    private final AwardEditionRepository editions = mock(AwardEditionRepository.class);
    private final AwardPreVoteEditionLockRepository locks = mock(AwardPreVoteEditionLockRepository.class);
    private final AwardPopularContextWindowRepository windows = mock(AwardPopularContextWindowRepository.class);
    private final AwardPreVoteFinalistRepository finalists = mock(AwardPreVoteFinalistRepository.class);
    private final AwardRegistrationRepository registrations = mock(AwardRegistrationRepository.class);
    private final AwardRegistrationEntryRepository entries = mock(AwardRegistrationEntryRepository.class);
    private final UserAccountRepository users = mock(UserAccountRepository.class);
    private final CurrentUserService currentUser = mock(CurrentUserService.class);
    private final SportsCatalogService catalog = mock(SportsCatalogService.class);
    private final AwardCpfCipher cipher = mock(AwardCpfCipher.class);
    private final AwardEdition edition = mock(AwardEdition.class);
    private final UserAccount admin = mock(UserAccount.class);
    private final UserAccount owner = mock(UserAccount.class);
    private final AwardRegistrationGender gender = AwardRegistrationGender.MALE;
    private final AwardRegistrationContestCategory contest = AwardRegistrationContestCategory.BEAUTIFUL_GOAL;
    private final AwardPopularContext context = new AwardPopularContext(908, 3, 1, gender, contest);
    private final Clock clock = Clock.fixed(Instant.parse("2026-11-27T12:00:00Z"), ZoneOffset.UTC);
    private final AwardManualPopularRegistrationService service = new AwardManualPopularRegistrationService(
            editions, locks, windows, finalists, registrations, entries, users, currentUser, catalog, cipher, clock);

    @BeforeEach
    void setup() {
        when(currentUser.userId()).thenReturn(adminId);
        when(users.findById(adminId)).thenReturn(Optional.of(admin));
        when(admin.getRole()).thenReturn(UserRole.ADMIN);
        when(locks.lockEdition(editionId)).thenReturn(Optional.of(edition));
        when(edition.getSeason()).thenReturn(2026);
        when(windows.findByEditionIdAndEventIdAndDivisionIdAndCategoryIdAndGenderAndContestCategory(
                editionId, 908, 3, 1, gender, contest)).thenReturn(Optional.empty());
        when(catalog.divisions(2026, gender.catalogTitle())).thenReturn(List.of(new CatalogItemView(3, "A1")));
        when(catalog.categories(2026, gender.catalogTitle(), 3)).thenReturn(List.of(new CatalogCategoryView(1, "Sub-7", 908)));
        when(catalog.teams(908)).thenReturn(List.of(new TeamView("123", "Clube", "Clube", null)));
        when(users.findByEmail("responsavel@example.org")).thenReturn(Optional.of(owner));
        when(owner.getStatus()).thenReturn(UserStatus.ACTIVE);
        when(owner.getRole()).thenReturn(UserRole.USER);
        when(owner.getId()).thenReturn(ownerId);
        when(owner.getChildInstagram()).thenReturn("@atleta");
        when(registrations.findByEditionIdAndRepresentativeUserId(editionId, ownerId)).thenReturn(Optional.empty());
        when(registrations.nextRegistrationNumber()).thenReturn(123L);
        when(cipher.encrypt("52998224725")).thenReturn("encrypted");
        when(registrations.saveAndFlush(any(AwardRegistration.class))).thenAnswer(i -> i.getArgument(0));
        when(entries.saveAndFlush(any(AwardRegistrationEntry.class))).thenAnswer(i -> i.getArgument(0));
    }

    private AwardManualPopularRegistrationService.Request request() {
        return new AwardManualPopularRegistrationService.Request(context, "responsavel@example.org", "52998224725",
                "Atleta Teste", "@atleta", "123", "https://example.org/video.mp4", true);
    }

    @Test
    void blocksAnyExistingWindowBeforeWriting() {
        when(windows.findByEditionIdAndEventIdAndDivisionIdAndCategoryIdAndGenderAndContestCategory(
                editionId, 908, 3, 1, gender, contest)).thenReturn(Optional.of(mock(AwardPopularContextWindow.class)));
        assertThrows(BusinessException.class, () -> service.register(editionId, request()));
        verify(registrations, never()).saveAndFlush(any());
        verify(entries, never()).saveAndFlush(any());
    }

    @Test
    void blocksHomologatedFinalistsEvenWithoutWindow() {
        when(finalists.existsByEditionIdAndEventIdAndDivisionIdAndCategoryIdAndGenderAndContestCategory(
                editionId, 908, 3, 1, gender, contest)).thenReturn(true);
        assertThrows(BusinessException.class, () -> service.register(editionId, request()));
        verify(entries, never()).saveAndFlush(any());
    }

    @Test
    void rejectsNonAdministrator() {
        when(admin.getRole()).thenReturn(UserRole.USER);
        assertThrows(BusinessException.class, () -> service.register(editionId, request()));
        verifyNoInteractions(locks, entries);
    }

    @Test
    void createsSubmittedRegistrationAndApprovedEntryWithActualOwnerAndReviewer() {
        var result = service.register(editionId, request());
        var reg = org.mockito.ArgumentCaptor.forClass(AwardRegistration.class);
        var entry = org.mockito.ArgumentCaptor.forClass(AwardRegistrationEntry.class);
        verify(registrations).saveAndFlush(reg.capture());
        verify(entries).saveAndFlush(entry.capture());
        assertEquals(ownerId, reg.getValue().getRepresentativeUserId());
        assertEquals(AwardRegistrationStatus.SUBMITTED, reg.getValue().getStatus());
        assertEquals("encrypted", reg.getValue().getRepresentativeCpfEncrypted());
        assertEquals(AwardRegistrationReviewStatus.APPROVED, entry.getValue().getReviewStatus());
        assertEquals(adminId, entry.getValue().getReviewedByUserId());
        assertEquals(result.registrationId(), entry.getValue().getRegistrationId());
        assertEquals(result.entryId(), entry.getValue().getId());
    }

    @Test
    void refusesDuplicateModalityWithoutReplacingExistingEntry() {
        var existing = new AwardRegistration(50, editionId, ownerId, "encrypted", "Atleta Teste", "@atleta", "atleta",
                908, 3, "A1", 1, "Sub-7", "123", "Clube", gender);
        existing.submit(clock.instant());
        when(registrations.findByEditionIdAndRepresentativeUserId(editionId, ownerId)).thenReturn(Optional.of(existing));
        when(entries.findByRegistrationIdOrderByCreatedAtAsc(existing.getId())).thenReturn(List.of(
                new AwardRegistrationEntry(existing.getId(), contest, AwardRegistrationMediaSource.LINK, "https://example.org/old")));
        assertThrows(BusinessException.class, () -> service.register(editionId, request()));
        verify(registrations, never()).saveAndFlush(any());
        verify(entries, never()).saveAndFlush(any());
    }
}
