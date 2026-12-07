package br.com.dnafutsal.backend.awards.application;

import br.com.dnafutsal.backend.awards.api.AwardPreVoteContextRequest;
import br.com.dnafutsal.backend.awards.domain.AwardEdition;
import br.com.dnafutsal.backend.awards.domain.AwardPreVoteFinalist;
import br.com.dnafutsal.backend.awards.domain.AwardPreVoteScore;
import br.com.dnafutsal.backend.awards.domain.AwardRegistrationContestCategory;
import br.com.dnafutsal.backend.awards.domain.AwardRegistration;
import br.com.dnafutsal.backend.awards.domain.AwardRegistrationEntry;
import br.com.dnafutsal.backend.awards.domain.AwardRegistrationGender;
import br.com.dnafutsal.backend.awards.domain.AwardRegistrationMediaSource;
import br.com.dnafutsal.backend.awards.infrastructure.AwardEditionRepository;
import br.com.dnafutsal.backend.awards.infrastructure.AwardPopularContextWindowRepository;
import br.com.dnafutsal.backend.awards.domain.AwardPopularContextWindow;
import br.com.dnafutsal.backend.awards.api.AwardPopularContext;
import org.springframework.test.util.ReflectionTestUtils;
import br.com.dnafutsal.backend.awards.infrastructure.AwardPreVoteEditionLockRepository;
import br.com.dnafutsal.backend.awards.infrastructure.AwardPreVoteFinalistRepository;
import br.com.dnafutsal.backend.awards.infrastructure.AwardPreVoteTieDecisionRepository;
import br.com.dnafutsal.backend.awards.infrastructure.AwardPreVoteQueryRepository;
import br.com.dnafutsal.backend.awards.infrastructure.AwardPreVoteScoreRepository;
import br.com.dnafutsal.backend.awards.infrastructure.AwardRegistrationEntryRepository;
import br.com.dnafutsal.backend.awards.infrastructure.AwardRegistrationRepository;
import br.com.dnafutsal.backend.identity.application.CurrentUserService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class AwardPreVoteServiceTest {
    @Mock CurrentUserService currentUser;
    @Mock AwardEditionRepository editions;
    @Mock AwardPreVoteEditionLockRepository editionLocks;
    @Mock AwardRegistrationRepository registrations;
    @Mock AwardRegistrationEntryRepository entries;
    @Mock AwardPreVoteQueryRepository queries;
    @Mock AwardPreVoteScoreRepository scores;
    @Mock AwardPreVoteFinalistRepository finalists;
    @Mock AwardPopularContextWindowRepository windows;
    @Mock AwardPreVoteTieDecisionRepository tieDecisions;
    @Mock AwardEdition edition;

    private AwardPreVoteService service;
    private final UUID editionId = UUID.randomUUID();
    private final UUID adminId = UUID.randomUUID();
    private final AwardPreVoteContextRequest context = new AwardPreVoteContextRequest(
            908, 3, 12, AwardRegistrationGender.MALE, AwardRegistrationContestCategory.BEST_DRIBBLE);

    @BeforeEach
    void prepare() {
        service = new AwardPreVoteService(currentUser, editions, editionLocks, registrations, entries,
                queries, scores, finalists, tieDecisions, mock(AwardPopularReadinessService.class),
                Clock.systemUTC(), mock(AwardRegistrationReopeningService.class), windows);
    }

    private List<AwardRegistrationEntry> prepareEntries(int... grades) {
        List<AwardRegistrationEntry> approved = new ArrayList<>();
        List<AwardPreVoteScore> evaluations = new ArrayList<>();
        for (int grade : grades) {
            AwardRegistrationEntry entry = new AwardRegistrationEntry(UUID.randomUUID(),
                    AwardRegistrationContestCategory.BEST_DRIBBLE,
                    AwardRegistrationMediaSource.LINK, "https://example.com/video");
            entry.approveReview(adminId, Instant.now());
            approved.add(entry);
            evaluations.add(new AwardPreVoteScore(entry.getId(), adminId, entry.getReviewedAt(), grade));
        }
        when(editionLocks.lockEdition(editionId)).thenReturn(Optional.of(edition));
        when(queries.findApproved(editionId, 908, 3, 12,
                AwardRegistrationGender.MALE, AwardRegistrationContestCategory.BEST_DRIBBLE))
                .thenReturn(approved);
        lenient().when(scores.findByEntryIdIn(anyCollection())).thenReturn(evaluations);
        when(finalists.findByEditionIdAndEventIdAndDivisionIdAndCategoryIdAndGenderAndContestCategoryOrderByRankAsc(
                editionId, 908, 3, 12, AwardRegistrationGender.MALE, AwardRegistrationContestCategory.BEST_DRIBBLE))
                .thenReturn(List.of());
        return approved;
    }

    @Test
    void scoresNewAdministrativeEntryInPausedDisputeWithoutRewritingFinalists() {
        Instant finalized = Instant.parse("2026-11-01T12:00:00Z");
        var registration = AwardRegistration.administrative(123, editionId, adminId,
                "Atleta novo", "@atleta", "atleta", 908, 3, "A1", 12, "Sub-12", "123", "Clube",
                AwardRegistrationGender.MALE);
        registration.submit(finalized.plusSeconds(60));
        var entry = new AwardRegistrationEntry(registration.getId(), context.contestCategory(),
                AwardRegistrationMediaSource.LINK, "https://example.com/video");
        ReflectionTestUtils.setField(entry, "createdAt", finalized.plusSeconds(60));
        entry.approveReview(adminId, finalized.plusSeconds(60));
        var published = new AwardPreVoteFinalist(editionId, 908, 3, 12, context.gender(),
                context.contestCategory(), UUID.randomUUID(), 1, java.math.BigDecimal.TEN, 1, finalized, adminId);
        var window = new AwardPopularContextWindow(editionId, new AwardPopularContext(908, 3, 12,
                context.gender(), context.contestCategory()), finalized, finalized.plusSeconds(3600));
        window.pause(finalized.plusSeconds(30));
        when(currentUser.userId()).thenReturn(adminId);
        when(editionLocks.lockEdition(editionId)).thenReturn(Optional.of(edition));
        when(edition.getId()).thenReturn(editionId);
        when(entries.findById(entry.getId())).thenReturn(Optional.of(entry));
        when(registrations.findById(registration.getId())).thenReturn(Optional.of(registration));
        when(registrations.findAllById(any())).thenReturn(List.of(registration));
        when(finalists.findByEditionIdAndEventIdAndDivisionIdAndCategoryIdAndGenderAndContestCategoryOrderByRankAsc(
                editionId, 908, 3, 12, context.gender(), context.contestCategory())).thenReturn(List.of(published));
        when(windows.lockForClose(editionId, 908, 3, 12, context.gender(), context.contestCategory()))
                .thenReturn(Optional.of(window));
        when(windows.findByEditionIdAndEventIdAndDivisionIdAndCategoryIdAndGenderAndContestCategory(
                editionId, 908, 3, 12, context.gender(), context.contestCategory())).thenReturn(Optional.of(window));
        when(queries.findApproved(editionId, 908, 3, 12, context.gender(), context.contestCategory()))
                .thenReturn(List.of(entry));
        when(scores.findByEntryIdIn(anyCollection())).thenReturn(List.of(
                new AwardPreVoteScore(entry.getId(), adminId, entry.getReviewedAt(), 9)));
        var result = service.score(editionId, entry.getId(), 9);
        assertThat(result.published()).isTrue();
        assertThat(result.readyToFinalize()).isFalse();
        assertThat(result.entries().get(0).canScore()).isTrue();
        assertThat(result.entries().get(0).myScore()).isEqualTo(9);
        assertThat(result.entries().get(0).finalistRank()).isNull();
        verify(scores).saveAndFlush(any(AwardPreVoteScore.class));
        verify(finalists, never()).save(any());
        verify(windows).lockForClose(editionId, 908, 3, 12, context.gender(), context.contestCategory());

        assertThat(AwardPreVoteService.canScoreLateCandidate(registration, entry, List.of(published), false)).isFalse();
        ReflectionTestUtils.setField(entry, "createdAt", finalized.minusSeconds(1));
        assertThat(AwardPreVoteService.canScoreLateCandidate(registration, entry, List.of(published), true)).isFalse();
        assertThatThrownBy(() -> service.score(editionId, entry.getId(), 10))
                .hasMessageContaining("finalistas já foi publicado");
        ReflectionTestUtils.setField(entry, "createdAt", finalized.plusSeconds(60));
        var sameEntryFinalist = new AwardPreVoteFinalist(editionId, 908, 3, 12, context.gender(),
                context.contestCategory(), entry.getId(), 1, java.math.BigDecimal.TEN, 1, finalized, adminId);
        assertThat(AwardPreVoteService.canScoreLateCandidate(registration, entry, List.of(sameEntryFinalist), true)).isFalse();
        ReflectionTestUtils.setField(registration, "adminCreatedBy", null);
        assertThat(AwardPreVoteService.canScoreLateCandidate(registration, entry, List.of(published), true)).isFalse();
        ReflectionTestUtils.setField(registration, "adminCreatedBy", adminId);
        Instant resumedAt = Instant.now();
        window.resume(resumedAt, resumedAt.plusSeconds(3600));
        assertThatThrownBy(() -> service.score(editionId, entry.getId(), 10))
                .hasMessageContaining("finalistas já foi publicado");
        verify(scores, times(1)).saveAndFlush(any(AwardPreVoteScore.class));
        verify(finalists, never()).save(any());
    }

    @Test
    void rejectsOutOfRangeScore() {
        assertThatThrownBy(() -> service.score(editionId, UUID.randomUUID(), 0))
                .hasMessageContaining("entre 1 e 10");
        verifyNoInteractions(editionLocks, scores);
    }

    @Test
    void rejectsTieAtThirdPlace() {
        prepareEntries(10, 9, 8, 8);
        assertThatThrownBy(() -> service.finalizeContext(editionId, context))
                .hasMessageContaining("empate");
        verify(finalists, never()).save(any());
    }

    @Test
    void publishesFourCandidatesOnlyForAuthorizedTie() {
        List<AwardRegistrationEntry> approved = prepareEntries(10, 9, 8, 8, 8, 7);
        when(finalists.allowsFourFinalists(editionId, 908, 3, 12, "MALE", "BEST_DRIBBLE"))
                .thenReturn(true);
        when(finalists.selectedFourFinalists(editionId)).thenReturn(List.of(
                approved.get(0).getId(), approved.get(1).getId(),
                approved.get(2).getId(), approved.get(4).getId()));
        when(currentUser.userId()).thenReturn(adminId);
        when(edition.getId()).thenReturn(editionId);
        List<AwardRegistration> registrationMocks = new ArrayList<>();
        for (int index = 0; index < approved.size(); index++) {
            AwardRegistration registration = mock(AwardRegistration.class);
            when(registration.getId()).thenReturn(approved.get(index).getRegistrationId());
            when(registration.getRegistrationNumber()).thenReturn(index + 1L);
            lenient().when(registration.getAthleteName()).thenReturn("Atleta " + index);
            registrationMocks.add(registration);
        }
        when(registrations.findAllById(any())).thenReturn(registrationMocks);
        service.finalizeContext(editionId, context);
        ArgumentCaptor<AwardPreVoteFinalist> capture = ArgumentCaptor.forClass(AwardPreVoteFinalist.class);
        verify(finalists, times(4)).save(capture.capture());
        assertThat(capture.getAllValues()).extracting(AwardPreVoteFinalist::getRank)
                .containsExactly((short) 1, (short) 2, (short) 3, (short) 4);
        assertThat(capture.getAllValues()).extracting(AwardPreVoteFinalist::getEntryId)
                .containsExactly(approved.get(0).getId(), approved.get(1).getId(),
                        approved.get(2).getId(), approved.get(4).getId());
    }

    @Test
    void rejectsManualTieDecisionThatIncludesTopFiveThirdPerson() {
        List<AwardRegistrationEntry> approved = prepareEntries(10, 9, 8, 8, 8, 7);
        when(finalists.allowsFourFinalists(editionId, 908, 3, 12, "MALE", "BEST_DRIBBLE"))
                .thenReturn(true);
        when(finalists.selectedFourFinalists(editionId)).thenReturn(List.of(
                approved.get(0).getId(), approved.get(1).getId(),
                approved.get(2).getId(), approved.get(5).getId()));
        assertThatThrownBy(() -> service.finalizeContext(editionId, context))
                .hasMessageContaining("decisao administrativa");
        verify(finalists, never()).save(any());
    }

    @Test
    void rejectsFifthCandidateTiedUnderExceptionalRule() {
        prepareEntries(10, 9, 8, 8, 8);
        when(finalists.allowsFourFinalists(editionId, 908, 3, 12, "MALE", "BEST_DRIBBLE"))
                .thenReturn(true);
        assertThatThrownBy(() -> service.finalizeContext(editionId, context))
                .hasMessageContaining("decisao administrativa");
        verify(finalists, never()).save(any());
    }

    @Test
    void publishesOnlyThreeBestCandidatesWithAverageSnapshot() {
        List<AwardRegistrationEntry> approved = prepareEntries(8, 10, 7, 9);
        when(currentUser.userId()).thenReturn(adminId);
        when(edition.getId()).thenReturn(editionId);
        List<AwardRegistration> registrationMocks = new ArrayList<>();
        for (int index = 0; index < approved.size(); index++) {
            AwardRegistration registration = mock(AwardRegistration.class);
            when(registration.getId()).thenReturn(approved.get(index).getRegistrationId());
            when(registration.getRegistrationNumber()).thenReturn(index + 1L);
            lenient().when(registration.getAthleteName()).thenReturn("Atleta " + index);
            registrationMocks.add(registration);
        }
        when(registrations.findAllById(any())).thenReturn(registrationMocks);
        service.finalizeContext(editionId, context);

        ArgumentCaptor<AwardPreVoteFinalist> capture = ArgumentCaptor.forClass(AwardPreVoteFinalist.class);
        verify(finalists, times(3)).save(capture.capture());
        List<AwardPreVoteFinalist> saved = capture.getAllValues();
        assertThat(saved).extracting(AwardPreVoteFinalist::getEntryId).containsExactly(
                approved.get(1).getId(), approved.get(3).getId(), approved.get(0).getId());
        assertThat(saved).extracting(AwardPreVoteFinalist::getRank).containsExactly((short) 1, (short) 2, (short) 3);
    }

    @Test
    void rejectsWhenOneVideoDoesNotHaveSameReviewPanel() {
        List<AwardRegistrationEntry> approved = prepareEntries(10, 9, 8);
        List<AwardPreVoteScore> uneven = List.of(
                new AwardPreVoteScore(approved.get(0).getId(), adminId, approved.get(0).getReviewedAt(), 10),
                new AwardPreVoteScore(approved.get(1).getId(), UUID.randomUUID(), approved.get(1).getReviewedAt(), 9),
                new AwardPreVoteScore(approved.get(2).getId(), adminId, approved.get(2).getReviewedAt(), 8));
        when(scores.findByEntryIdIn(anyCollection())).thenReturn(uneven);
        assertThatThrownBy(() -> service.finalizeContext(editionId, context))
                .hasMessageContaining("mesmo conjunto");
        verify(finalists, never()).save(any());
    }
}
