package br.com.dnafutsal.backend.awards.application;

import br.com.dnafutsal.backend.awards.domain.AwardEdition;
import br.com.dnafutsal.backend.awards.domain.AwardEditionStatus;
import br.com.dnafutsal.backend.awards.domain.AwardRegistrationGender;
import br.com.dnafutsal.backend.awards.infrastructure.AwardEditionRepository;
import br.com.dnafutsal.backend.common.BusinessException;
import br.com.dnafutsal.backend.common.TokenSupport;
import br.com.dnafutsal.backend.config.AppProperties;
import br.com.dnafutsal.backend.identity.application.CurrentUserService;
import br.com.dnafutsal.backend.sports.application.SportsCatalogService;
import br.com.dnafutsal.backend.sports.application.SportsQueryService;
import br.com.dnafutsal.backend.sports.application.SportsSnapshotService;
import br.com.dnafutsal.backend.sports.domain.*;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class AwardFemaleEligibilityTest {
    // Synthetic IDs: no dependency on the current production catalog.
    private static final long EVENT = 1701L;
    private static final long DIVISION = 41L;
    private static final long CATEGORY = 71L;
    private static final Instant NOW = Instant.parse("2026-12-02T12:00:00Z");
    private final AwardEditionRepository editions = mock(AwardEditionRepository.class);
    private final SportsCatalogService catalog = mock(SportsCatalogService.class);
    private final SportsSnapshotService snapshots = mock(SportsSnapshotService.class);
    private final SportsQueryService keys = mock(SportsQueryService.class);
    private final JdbcTemplate eligibilityJdbc = mock(JdbcTemplate.class);
    private final JdbcTemplate inviteJdbc = mock(JdbcTemplate.class);
    private final CurrentUserService user = mock(CurrentUserService.class);
    private final Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);
    private final AwardEdition edition = new AwardEdition("premio-dna-2026", "Premio DNA", 2026,
            AwardEditionStatus.OPEN, null, null);
    private final TeamView goldTeam = new TeamView("10", "Clube Ouro", null, null);
    private final TeamView silverTeam = new TeamView("20", "Clube Prata", null, null);
    private final AwardGoldEligibilityService eligibility = new AwardGoldEligibilityService(
            editions, catalog, snapshots, keys, mock(AwardLiveRosterService.class), eligibilityJdbc, clock);
    private final CoachCategoryLinkService links = new CoachCategoryLinkService(
            inviteJdbc, editions, catalog, eligibility, new TokenSupport(), user,
            new AppProperties("https://dna.example/", List.of("https://dna.example"), "America/Sao_Paulo"), clock);

    @Test
    void femalePreviewInvitationAndVotingUseTheOfficialFemaleCatalog() {
        configure("Campeonato Paulista Feminino", 2026);
        when(keys.competitionKeys(new SportsFilter(EVENT, null), "PAULISTA")).thenReturn(List.of(
                new CompetitionKeyView("10", "Clube Ouro", CompetitionKey.GOLD),
                new CompetitionKeyView("20", "Clube Prata", CompetitionKey.SILVER)));
        when(catalog.teams(EVENT)).thenReturn(List.of(goldTeam, silverTeam));
        when(user.userId()).thenReturn(UUID.randomUUID());

        var report = eligibility.preview(edition.getId(), EVENT, DIVISION, CATEGORY, "PAULISTA");
        assertThat(report.teams()).extracting(AwardGoldEligibilityService.Team::id).containsExactly("10");
        assertThat(report.unresolvedTeams()).isEmpty();
        var invitation = links.create(edition.getId(), request());
        assertThat(invitation.link().gender()).isEqualTo("FEMALE");
        assertThat(invitation.link().eventId()).isEqualTo(EVENT);
        assertThat(invitation.link().available()).isTrue();
        assertThat(invitation.accessUrl()).startsWith("https://dna.example/premio-dna/tecnicos/convite/");
        eligibility.requireEligible(edition.getId(), EVENT, DIVISION, CATEGORY, "10");
        assertThatThrownBy(() -> eligibility.requireEligible(edition.getId(), EVENT, DIVISION, CATEGORY, "20"))
                .isInstanceOf(BusinessException.class).hasMessageContaining("Chave Ouro");
        verify(catalog, never()).categories(2026, DIVISION);
        verify(catalog, never()).categories(2026, "Paulista", DIVISION);
        verifyNoInteractions(eligibilityJdbc);
        verify(inviteJdbc).update(any(String.class), any(), any(), any(), any(), any(), any(),
                any(), any(), any(), any());
    }

    @Test
    void acceptsShortFemaleTitleWithCaseAndWhitespaceDifferences() {
        configure("  PAULISTA   FEMININO  ", 2026);
        when(catalog.teams(EVENT)).thenReturn(List.of(goldTeam));
        when(keys.competitionKeys(new SportsFilter(EVENT, null), "PAULISTA")).thenReturn(List.of(
                new CompetitionKeyView("10", "Clube Ouro", CompetitionKey.GOLD)));
        assertThat(eligibility.eligibleTeamIds(edition.getId(), EVENT, DIVISION, CATEGORY))
                .containsExactly("10");
        verify(catalog, never()).categories(2026, DIVISION);
    }

    @Test
    void rejectsMismatchedEventEvenWhenCategoryIdExists() {
        configure("Paulista Feminino", 2026);
        when(catalog.categories(2026, "Paulista Feminino", DIVISION)).thenReturn(List.of(
                new CatalogCategoryView(CATEGORY, "Sub-15", EVENT + 1)));
        assertThatThrownBy(() -> eligibility.preview(edition.getId(), EVENT, DIVISION, CATEGORY, "PAULISTA"))
                .isInstanceOf(BusinessException.class).hasMessageContaining("O evento não corresponde");
        verifyNoInteractions(keys, eligibilityJdbc, inviteJdbc);
    }

    @Test
    void rejectsCategoryOutsideOfficialFemaleDivision() {
        configure("Paulista Feminino", 2026);
        when(catalog.categories(2026, "Paulista Feminino", DIVISION)).thenReturn(List.of());
        assertThatThrownBy(() -> eligibility.preview(edition.getId(), EVENT, DIVISION, CATEGORY, "PAULISTA"))
                .isInstanceOf(BusinessException.class).hasMessageContaining("A categoria não pertence");
        verifyNoInteractions(keys, eligibilityJdbc, inviteJdbc);
    }

    @Test
    void rejectsDifferentSeasonBeforeLoadingCatalog() {
        configure("Paulista Feminino", 2025);
        assertThatThrownBy(() -> eligibility.preview(edition.getId(), EVENT, DIVISION, CATEGORY, "PAULISTA"))
                .isInstanceOf(BusinessException.class).hasMessageContaining("temporada do evento");
        verifyNoInteractions(catalog, keys, eligibilityJdbc, inviteJdbc);
    }

    @Test
    void missingGoldDoesNotAutomaticallyMakeAllFemaleTeamsEligible() {
        configure("Paulista Feminino", 2026);
        when(catalog.teams(EVENT)).thenReturn(List.of(silverTeam));
        when(keys.competitionKeys(new SportsFilter(EVENT, null), "PAULISTA")).thenReturn(List.of(
                new CompetitionKeyView("20", "Clube Prata", CompetitionKey.SILVER)));
        assertThat(eligibility.eligibleTeamIds(edition.getId(), EVENT, DIVISION, CATEGORY)).isEmpty();
        assertThatThrownBy(() -> links.create(edition.getId(), request()))
                .isInstanceOf(BusinessException.class).hasMessageContaining("Chave Ouro");
        verifyNoInteractions(eligibilityJdbc, inviteJdbc);
    }

    private CoachCategoryLinkService.CreateRequest request() {
        return new CoachCategoryLinkService.CreateRequest(EVENT, DIVISION, CATEGORY,
                AwardRegistrationGender.FEMALE, NOW.plusSeconds(3600));
    }

    private void configure(String title, int season) {
        when(editions.findById(edition.getId())).thenReturn(Optional.of(edition));
        if (season == edition.getSeason()) {
            when(catalog.categories(2026, "Paulista Feminino", DIVISION)).thenReturn(List.of(
                    new CatalogCategoryView(CATEGORY, "Sub-15", EVENT)));
        }
        when(snapshots.snapshot(EVENT)).thenReturn(new SportsSnapshot(
                new SportsEventView(EVENT, title, season, "Sub-15", "Única", null),
                List.of(goldTeam, silverTeam), List.of(), List.of(), List.of(), NOW));
    }
}
