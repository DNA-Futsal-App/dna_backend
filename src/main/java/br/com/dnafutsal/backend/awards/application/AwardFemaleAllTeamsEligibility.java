package br.com.dnafutsal.backend.awards.application;

import br.com.dnafutsal.backend.sports.domain.SportsEventView;
import br.com.dnafutsal.backend.sports.domain.TeamView;

import java.text.Normalizer;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/** Explicit 2026 award policy: all official clubs in Paulista Feminino Sub-20 and Principal. */
final class AwardFemaleAllTeamsEligibility {
    private static final Set<String> CATEGORIES = Set.of(
            "sub 20", "sub20", "sub 20 feminino", "sub20 feminino", "feminino sub 20", "feminino sub20",
            "principal", "principal feminino", "feminino principal");

    private AwardFemaleAllTeamsEligibility() { }

    static boolean applies(SportsEventView event, String stage, String officialCategory) {
        String title = normalize(event.title());
        return event.season() == 2026 && "PAULISTA".equals(stage)
                && (title.equals("paulista feminino") || title.equals("campeonato paulista feminino"))
                && CATEGORIES.contains(normalize(officialCategory));
    }

    static Resolution resolve(List<TeamView> officialTeams) {
        Map<String, TeamView> byId = new TreeMap<>();
        Set<String> unresolved = new TreeSet<>();
        for (TeamView team : officialTeams) {
            if (team == null || team.id() == null || team.id().isBlank()) {
                unresolved.add("equipe-oficial-sem-id");
            } else if (team.name() == null || team.name().isBlank()) {
                unresolved.add(team.id());
            } else {
                byId.putIfAbsent(team.id(), team);
            }
        }
        if (byId.isEmpty()) unresolved.add("catalogo-oficial-sem-equipes");
        // Do not release a partially identifiable roster if official data is malformed.
        if (!unresolved.isEmpty()) return new Resolution(List.of(), List.copyOf(unresolved));
        return new Resolution(byId.values().stream()
                .sorted(Comparator.comparing(TeamView::name, String.CASE_INSENSITIVE_ORDER)
                        .thenComparing(TeamView::id)).toList(), List.of());
    }

    private static String normalize(String value) {
        return Normalizer.normalize(value == null ? "" : value, Normalizer.Form.NFD)
                .replaceAll("\\p{M}", "").toLowerCase(Locale.ROOT)
                .replaceAll("[^\\p{L}\\p{N}]+", " ").trim();
    }

    record Resolution(List<TeamView> teams, List<String> unresolved) { }
}
