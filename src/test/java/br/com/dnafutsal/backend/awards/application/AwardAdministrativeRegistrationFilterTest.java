package br.com.dnafutsal.backend.awards.application;

import br.com.dnafutsal.backend.awards.domain.AwardRegistrationStatus;
import br.com.dnafutsal.backend.awards.infrastructure.*;
import br.com.dnafutsal.backend.identity.application.CurrentUserService;
import br.com.dnafutsal.backend.identity.domain.UserAccount;
import br.com.dnafutsal.backend.identity.domain.UserRole;
import br.com.dnafutsal.backend.identity.domain.UserStatus;
import br.com.dnafutsal.backend.identity.infrastructure.UserAccountRepository;
import br.com.dnafutsal.backend.sports.application.SportsCatalogService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.Clock;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.*;

class AwardAdministrativeRegistrationFilterTest {
    private final UUID editionId = UUID.randomUUID();
    private final AwardRegistrationRepository registrations = mock(AwardRegistrationRepository.class);
    private final UserAccountRepository users = mock(UserAccountRepository.class);
    private final CurrentUserService currentUser = mock(CurrentUserService.class);
    private final AwardAdministrativeRegistrationEditService service = new AwardAdministrativeRegistrationEditService(
            mock(AwardPreVoteEditionLockRepository.class), registrations,
            mock(AwardRegistrationEntryRepository.class), mock(AwardPopularContextWindowRepository.class),
            users, currentUser, mock(SportsCatalogService.class), mock(JdbcTemplate.class), Clock.systemUTC());

    @BeforeEach
    void authenticateAdministrator() {
        UUID adminId = UUID.randomUUID();
        UserAccount admin = mock(UserAccount.class);
        when(currentUser.userId()).thenReturn(adminId);
        when(users.findById(adminId)).thenReturn(Optional.of(admin));
        when(admin.getRole()).thenReturn(UserRole.ADMIN);
        when(admin.getStatus()).thenReturn(UserStatus.ACTIVE);
    }

    @Test
    void pausedFilterIsAppliedInRepositoryBeforePagination() {
        var page = PageRequest.of(2, 10, Sort.by("athleteName", "id"));
        when(registrations.findAdministrativeForEditPaused(editionId, AwardRegistrationStatus.SUBMITTED, "Santos", page))
                .thenReturn(Page.empty(page));
        assertTrue(service.list(editionId, " Santos ", 2, true).items().isEmpty());
        verify(registrations).findAdministrativeForEditPaused(editionId, AwardRegistrationStatus.SUBMITTED, "Santos", page);
        verifyNoMoreInteractions(registrations);
    }

    @Test
    void unfilteredSearchKeepsExistingRepositoryQuery() {
        var page = PageRequest.of(0, 10, Sort.by("athleteName", "id"));
        when(registrations.findAdministrativeForEdit(editionId, AwardRegistrationStatus.SUBMITTED, "", page))
                .thenReturn(Page.empty(page));
        assertTrue(service.list(editionId, "", 0).items().isEmpty());
        verify(registrations).findAdministrativeForEdit(editionId, AwardRegistrationStatus.SUBMITTED, "", page);
        verifyNoMoreInteractions(registrations);
    }
}
