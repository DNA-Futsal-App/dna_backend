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
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class AwardFemaleAllTeamsEligibilityTest {
    private static final long EVENT = 1901L; // synthetic event ID
    private static final long DIVISION = 4L;
    private static final long CATEGORY = 70L;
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
    private final List<TeamView> teams = IntStream.rangeClosed(1, 7)
            .mapToObj(i -> new TeamView(String.valueOf(i), "Clube " + i, null, null)).toList();
    private final AwardGoldEligibilityService eligibility = new AwardGoldEligibilityService(
            editions, catalog, snapshots, keys, mock(AwardLiveRosterService.class), eligibilityJdbc, clock);
    private final CoachCategoryLinkService links = new CoachCategoryLinkService(
            inviteJdbc, editions, catalog, eligibility, new TokenSupport(), user,
            new AppProperties("https://dna.example/", List.of("https://dna.example"), "America/Sao_Paulo"), clock);

    @Test
    void sub20InvitationAndVotingIncludeEveryOfficialClub() { verifyInvitation("Sub-20 Feminino"); }

    @Test
    void principalInvitationAndVotingIncludeEveryOfficialClub() { verifyInvitation("Principal Feminino"); }

    @Test
    void allClubsAreEligibleEvenWhenAnExplicitGoldKeyExists() {
        configure("Principal", "A2", teams);
        when(keys.competitionKeys(new SportsFilter(EVENT, null), "PAULISTA"))
                .thenReturn(List.of(new CompetitionKeyView("1", "Clube 1", CompetitionKey.GOLD)));
        assertThat(eligibility.eligibleTeamIds(edition.getId(), EVENT, DIVISION, CATEGORY))
                .containsExactlyInAnyOrder("1", "2", "3", "4", "5", "6", "7");
        verifyNoInteractions(keys);
    }

    @Test
    void emptyOfficialCatalogCannotReleaseInvitation() {
        configure("Sub-20", "A2", List.of());
        assertThatThrownBy(this::report).isInstanceOf(BusinessException.class)
                .hasMessageContaining("catalogo-oficial-sem-equipes");
        assertThatThrownBy(() -> links.create(edition.getId(), request()))
                .isInstanceOf(BusinessException.class);
        verifyNoInteractions(inviteJdbc, eligibilityJdbc, keys);
    }

    @Test
    void invalidOfficialClubDoesNotReleasePartialCandidates() {
        configure("Principal", "A2", List.of(teams.get(0), new TeamView("", "Sem ID", null, null)));
        assertThatThrownBy(this::report).isInstanceOf(BusinessException.class)
                .hasMessageContaining("equipe-oficial-sem-id");
        assertThatThrownBy(() -> eligibility.eligibleTeamIds(edition.getId(), EVENT, DIVISION, CATEGORY))
                .isInstanceOf(BusinessException.class);
    }

    @Test
    void otherFemaleCategoriesKeepOriginalGoldRule() {
        configure("Sub-18 Feminino", "A2", teams);
        when(keys.competitionKeys(new SportsFilter(EVENT, null), "PAULISTA"))
                .thenReturn(List.of(new CompetitionKeyView("1", "Clube 1", CompetitionKey.GOLD),
                        new CompetitionKeyView("2", "Clube 2", CompetitionKey.SILVER)));
        assertThat(eligibility.eligibleTeamIds(edition.getId(), EVENT, DIVISION, CATEGORY)).containsExactly("1");
    }

    @Test
    void scopeIsLimitedToTwoFemaleCategoriesInThe2026Paulista() {
        assertThat(AwardFemaleAllTeamsEligibility.applies(
                new SportsEventView(EVENT, "Campeonato Paulista", 2026, "Principal", "A2", null), "PAULISTA", "Principal")).isFalse();
        assertThat(AwardFemaleAllTeamsEligibility.applies(
                new SportsEventView(EVENT, "Campeonato Paulista Feminino", 2027, "Principal", "A2", null), "PAULISTA", "Principal")).isFalse();
        assertThat(AwardFemaleAllTeamsEligibility.applies(
                new SportsEventView(EVENT, "Campeonato Paulista Feminino", 2026, "Principal", "A2", null), "UNIAO", "Principal")).isFalse();
        assertThat(AwardFemaleAllTeamsEligibility.applies(
                new SportsEventView(EVENT, "Paulista Feminino", 2026, "Sub-20", "A1", null), "PAULISTA", "Sub-20")).isTrue();
    }

    @Test
    void duplicateOfficialIdsAreDeduplicated() {
        configure("Sub20", "A2", List.of(teams.get(0), teams.get(0), teams.get(1)));
        assertThat(report().teams()).extracting(AwardGoldEligibilityService.Team::id)
                .containsExactly("1", "2");
    }

    @Test
    void officialSub20CategoryControlsGoldEvenWhenSnapshotUsesDifferentLabel() {
        configure("Sub-20 Feminino", "A2", teams);
        snapshotCategory("Categoria de base");
        when(user.userId()).thenReturn(UUID.randomUUID());
        assertThat(report().teams()).extracting(AwardGoldEligibilityService.Team::id)
                .containsExactlyInAnyOrder("1", "2", "3", "4", "5", "6", "7");
        assertThat(report().unresolvedTeams()).isEmpty();
        assertThat(report().ambiguousTeamIds()).isEmpty();
        assertThat(links.create(edition.getId(), request()).link().available()).isTrue();
        verifyNoInteractions(keys);
    }

    @Test
    void officialPrincipalCategoryControlsGoldEvenWhenSnapshotUsesDifferentLabel() {
        configure("Principal Feminino", "A2", teams);
        snapshotCategory("Adulto");
        assertThat(report().teams()).hasSize(7);
        assertThat(report().unresolvedTeams()).isEmpty();
        assertThat(eligibility.eligibleTeamIds(edition.getId(), EVENT, DIVISION, CATEGORY)).hasSize(7);
        verifyNoInteractions(keys);
    }

    @Test
    void snapshotCannotExpandGoldForAnotherOfficialFemaleCategory() {
        configure("Sub-18 Feminino", "A2", teams);
        snapshotCategory("Principal Feminino");
        when(keys.competitionKeys(new SportsFilter(EVENT, null), "PAULISTA"))
                .thenReturn(List.of(new CompetitionKeyView("1", "Clube 1", CompetitionKey.GOLD)));
        assertThat(report().teams()).extracting(AwardGoldEligibilityService.Team::id).containsExactly("1");
    }

    private void snapshotCategory(String category) {
        when(snapshots.snapshot(EVENT)).thenReturn(new SportsSnapshot(
                new SportsEventView(EVENT, "Campeonato Paulista Feminino", 2026, category, "A2", null),
                teams, List.of(), List.of(), List.of(), NOW));
    }

    private void verifyInvitation(String category) {
        configure(category, "A2", teams);
        when(user.userId()).thenReturn(UUID.randomUUID());
        assertThat(report().teams()).extracting(AwardGoldEligibilityService.Team::id)
                .containsExactlyInAnyOrder("1", "2", "3", "4", "5", "6", "7");
        assertThat(report().unresolvedTeams()).isEmpty();
        var invitation = links.create(edition.getId(), request());
        assertThat(invitation.link().available()).isTrue();
        assertThat(invitation.link().gender()).isEqualTo("FEMALE");
        eligibility.requireEligible(edition.getId(), EVENT, DIVISION, CATEGORY, "7");
        assertThatThrownBy(() -> eligibility.requireEligible(edition.getId(), EVENT, DIVISION, CATEGORY, "999"))
                .isInstanceOf(BusinessException.class);
        verifyNoInteractions(eligibilityJdbc, keys);
    }

    private AwardGoldEligibilityService.Report report() {
        return eligibility.preview(edition.getId(), EVENT, DIVISION, CATEGORY, "PAULISTA");
    }

    private CoachCategoryLinkService.CreateRequest request() {
        return new CoachCategoryLinkService.CreateRequest(EVENT, DIVISION, CATEGORY,
                AwardRegistrationGender.FEMALE, NOW.plusSeconds(3600));
    }

    private void configure(String category, String division, List<TeamView> official) {
        when(editions.findById(edition.getId())).thenReturn(Optional.of(edition));
        when(catalog.categories(2026, "Paulista Feminino", DIVISION))
                .thenReturn(List.of(new CatalogCategoryView(CATEGORY, category, EVENT)));
        when(catalog.teams(EVENT)).thenReturn(official);
        when(snapshots.snapshot(EVENT)).thenReturn(new SportsSnapshot(
                new SportsEventView(EVENT, "Campeonato Paulista Feminino", 2026, category, division, null),
                teams, List.of(), List.of(), List.of(), NOW));
    }
}
