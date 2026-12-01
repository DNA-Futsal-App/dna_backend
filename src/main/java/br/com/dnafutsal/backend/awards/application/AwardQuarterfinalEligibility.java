package br.com.dnafutsal.backend.awards.application;

import br.com.dnafutsal.backend.sports.domain.MatchView;
import br.com.dnafutsal.backend.sports.domain.SportsSnapshot;
import br.com.dnafutsal.backend.sports.domain.StandingView;
import br.com.dnafutsal.backend.sports.domain.TeamView;

import java.text.Normalizer;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;

/** Awards-only exception for the two 2026 male Paulista A1 events without Gold keys. */
final class AwardQuarterfinalEligibility {
    private static final int SEASON = 2026;
    private static final long A1 = 3;
    private static final long SUB_20 = 912;
    private static final long PRINCIPAL = 917;
    private static final int EXPECTED_TEAMS = 8;
    private static final Pattern QUARTERFINAL = Pattern.compile("\\bquartas?\\b");
    private static final Pattern OTHER_PHASE = Pattern.compile(
            "\\b(?:pre|oitavas?|semi\\w*|copa|torneio|uniao|ciro|fontao|prata|bronze|rubi|classificatoria)\\b");

    private AwardQuarterfinalEligibility() { }

    static boolean isTargetEvent(long eventId, long divisionId) {
        return divisionId == A1 && (eventId == SUB_20 || eventId == PRINCIPAL);
    }

    static boolean applies(int season, long eventId, long divisionId) {
        return season == SEASON && isTargetEvent(eventId, divisionId);
    }

    static Resolution resolve(SportsSnapshot snapshot, Map<String, TeamView> officialTeams) {
        Set<String> ids = new TreeSet<>();
        Set<String> unresolved = new TreeSet<>();
        for (MatchView match : snapshot.matches()) {
            if (match.eventId() != snapshot.event().eventId() || !quarterfinal(match.phase(), null)) continue;
            observe(match.homeTeam(), ids, unresolved);
            observe(match.awayTeam(), ids, unresolved);
        }
        for (StandingView row : snapshot.standings()) {
            if (quarterfinal(row.phase(), row.group())) {
                observe(row.team(), ids, unresolved);
            }
        }
        for (String id : ids) {
            TeamView official = officialTeams.get(id);
            if (official == null || official.name() == null || official.name().isBlank()) {
                unresolved.add(id);
            }
        }
        // Never infer the bracket from the ranking, and never release a partial bracket.
        if (ids.size() != EXPECTED_TEAMS) {
            unresolved.add("quartas-equipes-identificadas:" + ids.size() + "/" + EXPECTED_TEAMS);
        }
        if (!unresolved.isEmpty()) {
            return new Resolution(List.of(), List.copyOf(unresolved));
        }
        List<TeamView> teams = ids.stream().map(officialTeams::get)
                .sorted(Comparator.comparing(TeamView::name, String.CASE_INSENSITIVE_ORDER)
                        .thenComparing(TeamView::id)).toList();
        return new Resolution(teams, List.of());
    }

    private static void observe(TeamView team, Set<String> ids, Set<String> unresolved) {
        if (team == null || team.id() == null || team.id().isBlank()) {
            unresolved.add("quartas-equipe-sem-id");
        } else {
            ids.add(team.id());
        }
    }

    private static boolean quarterfinal(String phase, String group) {
        String p = normalize(phase);
        String g = normalize(group);
        String combined = p + " " + g;
        return !OTHER_PHASE.matcher(combined).find()
                && QUARTERFINAL.matcher(combined).find();
    }

    private static String normalize(String value) {
        return Normalizer.normalize(value == null ? "" : value, Normalizer.Form.NFD)
                .replaceAll("\\p{M}", "").toLowerCase(Locale.ROOT)
                .replaceAll("[^\\p{L}\\p{N}]+", " ").trim();
    }

    record Resolution(List<TeamView> teams, List<String> unresolved) { }
}
