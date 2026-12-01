package br.com.dnafutsal.backend.awards.application;

import br.com.dnafutsal.backend.awards.domain.AwardEdition;
import br.com.dnafutsal.backend.awards.domain.AwardEditionStatus;
import br.com.dnafutsal.backend.awards.infrastructure.AwardEditionRepository;
import br.com.dnafutsal.backend.common.BusinessException;
import br.com.dnafutsal.backend.sports.application.SportsCatalogService;
import br.com.dnafutsal.backend.sports.application.SportsQueryService;
import br.com.dnafutsal.backend.sports.application.SportsSnapshotService;
import br.com.dnafutsal.backend.sports.domain.*;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

class AwardQuarterfinalEligibilityServiceTest {
    @Test
    void previewAndVotingUseSameEightTeamsAndDoNotWriteDatabase() {
        for (long event : List.of(912L, 917L)) {
            String category = event == 912 ? "Sub-20" : "Principal";
            var editions = mock(AwardEditionRepository.class);
            var catalog = mock(SportsCatalogService.class);
            var snapshots = mock(SportsSnapshotService.class);
            var keys = mock(SportsQueryService.class);
            var jdbc = mock(JdbcTemplate.class);
            var edition = new AwardEdition("premio-dna-2026", "Premio DNA", 2026,
                    AwardEditionStatus.OPEN, null, null);
            List<TeamView> teams = IntStream.rangeClosed(1, 10)
                    .mapToObj(i -> new TeamView("" + i, "Clube " + i, null, null)).toList();
            List<MatchView> matches = new ArrayList<>();
            for (int i = 0; i < 8; i += 2) {
                matches.add(new MatchView("match-" + i, event, "Campeonato Paulista", 2026,
                        category, "A1", "Quartas de Final", teams.get(i), teams.get(i + 1),
                        1, 0, null, null, MatchStatus.FINISHED, false, null, null));
            }
            when(editions.findById(edition.getId())).thenReturn(Optional.of(edition));
            when(catalog.categories(2026, "Paulista", 3)).thenReturn(List.of(new CatalogCategoryView(71, category, event)));
            when(catalog.teams(event)).thenReturn(teams);
            when(keys.competitionKeys(new SportsFilter(event, null), "PAULISTA")).thenReturn(List.of());
            when(snapshots.snapshot(event)).thenReturn(new SportsSnapshot(
                    new SportsEventView(event, "Campeonato Paulista", 2026, category, "A1", null),
                    teams, matches, List.of(), List.of(), Instant.parse("2026-11-30T00:00:00Z")));
            var service = new AwardGoldEligibilityService(editions, catalog, snapshots, keys,
                    mock(AwardLiveRosterService.class), jdbc, Clock.systemUTC());
            var report = service.preview(edition.getId(), event, 3, 71, "PAULISTA");
            assertThat(report.teams()).hasSize(8);
            assertThat(report.unresolvedTeams()).isEmpty();
            assertThat(service.eligibleTeamIds(edition.getId(), event, 3, 71))
                    .containsExactlyInAnyOrder("1", "2", "3", "4", "5", "6", "7", "8");
            service.requireEligible(edition.getId(), event, 3, 71, "1");
            assertThatThrownBy(() -> service.requireEligible(edition.getId(), event, 3, 71, "9"))
                    .isInstanceOf(BusinessException.class);
            verifyNoInteractions(jdbc);
        }
    }
}
