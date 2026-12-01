package br.com.dnafutsal.backend.awards.application;

import br.com.dnafutsal.backend.sports.domain.MatchStatus;
import br.com.dnafutsal.backend.sports.domain.MatchView;
import br.com.dnafutsal.backend.sports.domain.SportsEventView;
import br.com.dnafutsal.backend.sports.domain.SportsSnapshot;
import br.com.dnafutsal.backend.sports.domain.StandingView;
import br.com.dnafutsal.backend.sports.domain.TeamView;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;

class AwardQuarterfinalEligibilityTest {
    @Test
    void scopesTheExceptionToTheTwoConfirmed2026A1Events() {
        assertThat(AwardQuarterfinalEligibility.applies(2026, 912, 3)).isTrue();
        assertThat(AwardQuarterfinalEligibility.applies(2026, 917, 3)).isTrue();
        assertThat(AwardQuarterfinalEligibility.applies(2026, 908, 3)).isFalse();
        assertThat(AwardQuarterfinalEligibility.applies(2026, 912, 4)).isFalse();
        assertThat(AwardQuarterfinalEligibility.applies(2027, 917, 3)).isFalse();
    }

    @Test
    void usesOnlyOfficialQuarterfinalTeamsAndDeduplicatesReturnLegs() {
        var teams = catalog();
        for (long event : List.of(912L, 917L)) {
            List<MatchView> matches = bracket(event, teams);
            matches.add(match(event, "Quartas de Finais", teams.get("2"), teams.get("1")));
            matches.add(match(event, "PRÉ-QUARTAS", teams.get("9"), teams.get("10")));
            matches.add(match(event, "Copa Ciro Fontão - Quartas", teams.get("11"), teams.get("12")));
            matches.add(match(event, "Torneio União - Quartas", teams.get("9"), teams.get("12")));
            matches.add(match(event, "Semifinal", teams.get("9"), teams.get("12")));
            var result = AwardQuarterfinalEligibility.resolve(snapshot(event, matches, List.of()), teams);
            assertThat(result.teams()).extracting(TeamView::id)
                    .containsExactlyInAnyOrder("1", "2", "3", "4", "5", "6", "7", "8");
            assertThat(result.unresolved()).isEmpty();
        }
    }

    @Test
    void canReadExplicitQuarterfinalStandingsWhenMatchesAreAbsent() {
        var teams = catalog();
        List<StandingView> standings = IntStream.rangeClosed(1, 8)
                .mapToObj(i -> standing("Quartas de Final", "JOGO " + i, teams.get("" + i))).toList();
        var result = AwardQuarterfinalEligibility.resolve(snapshot(917, List.of(), standings), teams);
        assertThat(result.teams()).hasSize(8);
        assertThat(result.unresolved()).isEmpty();
    }

    @Test
    void refusesIncompleteUnknownOrOversizedBrackets() {
        var teams = catalog();
        var matches = bracket(912, teams);
        matches.remove(3);
        var partial = AwardQuarterfinalEligibility.resolve(snapshot(912, matches, List.of()), teams);
        assertThat(partial.teams()).isEmpty();
        assertThat(partial.unresolved()).contains("quartas-equipes-identificadas:6/8");
        matches = bracket(912, teams);
        teams.remove("8");
        var unknown = AwardQuarterfinalEligibility.resolve(snapshot(912, matches, List.of()), teams);
        assertThat(unknown.teams()).isEmpty();
        assertThat(unknown.unresolved()).contains("8");
        teams = catalog();
        matches = bracket(912, teams);
        matches.add(match(912, "Quartas", teams.get("9"), teams.get("10")));
        assertThat(AwardQuarterfinalEligibility.resolve(snapshot(912, matches, List.of()), teams).teams()).isEmpty();
    }

    @Test
    void doesNotInventCandidatesFromGeneralRankingOrPreQuarterfinals() {
        var teams = catalog();
        var standings = List.of(standing("Classificatória", "Grupo único", teams.get("1")),
                standing("Quartas", "Pré-quartas", teams.get("2")),
                standing("Copa Ciro Fontão", "Quartas", teams.get("3")));
        assertThat(AwardQuarterfinalEligibility.resolve(snapshot(917, List.of(), standings), teams).teams()).isEmpty();
    }

    private Map<String, TeamView> catalog() {
        Map<String, TeamView> teams = new LinkedHashMap<>();
        for (int i = 1; i <= 12; i++) teams.put("" + i, new TeamView("" + i, "Clube " + i, null, null));
        return teams;
    }

    private List<MatchView> bracket(long event, Map<String, TeamView> teams) {
        List<MatchView> matches = new ArrayList<>();
        for (int i = 1; i <= 8; i += 2) {
            matches.add(match(event, "QUARTAS DE FINAL", teams.get("" + i), teams.get("" + (i + 1))));
        }
        return matches;
    }

    private MatchView match(long event, String phase, TeamView home, TeamView away) {
        return new MatchView(phase + home.id(), event, "Campeonato Paulista", 2026, "Sub-20", "A1", phase,
                home, away, 1, 0, null, null, MatchStatus.FINISHED, false, null, null);
    }

    private StandingView standing(String phase, String group, TeamView team) {
        return new StandingView(phase, group, 1, team, null, null, null, null, null, null,
                null, null, null, null, null, null);
    }

    private SportsSnapshot snapshot(long event, List<MatchView> matches, List<StandingView> standings) {
        return new SportsSnapshot(new SportsEventView(event, "Campeonato Paulista", 2026,
                event == 912 ? "Sub-20" : "Principal", "A1", null), List.of(), matches, standings,
                List.of(), Instant.parse("2026-11-30T00:00:00Z"));
    }
}
