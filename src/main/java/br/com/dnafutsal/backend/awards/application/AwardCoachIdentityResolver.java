package br.com.dnafutsal.backend.awards.application;

import br.com.dnafutsal.backend.awards.domain.AwardCandidate;
import br.com.dnafutsal.backend.awards.domain.AwardCandidateType;
import br.com.dnafutsal.backend.common.Errors;

import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/** Resolves nominal coach collisions before any candidate is refreshed or inserted. */
final class AwardCoachIdentityResolver {
    private AwardCoachIdentityResolver() { }

    static List<AwardTeamCandidateSnapshot.Candidate> resolve(
            AwardTeamCandidateSnapshot snapshot, Map<String, AwardCandidate> existing) {
        List<AwardTeamCandidateSnapshot.Candidate> resolved = new ArrayList<>();
        Map<String, Set<AwardTeamCandidateSnapshot.Candidate>> groups = new LinkedHashMap<>();
        for (var source : snapshot.candidates()) {
            if (source.type() != AwardCandidateType.COACH
                    || AwardCandidate.TEAM_COACH_VOTE_ROLE.equals(source.sourceRole())) {
                resolved.add(source);
                continue;
            }
            // Only identical payload rows are collapsed; different data is never silently discarded.
            groups.computeIfAbsent(source.sourceKey(), key -> new LinkedHashSet<>()).add(source);
        }

        for (var entry : groups.entrySet()) {
            var group = entry.getValue();
            var legacy = existing.get(entry.getKey());
            boolean shared = group.size() > 1;
            if (shared) {
                Set<String> names = new HashSet<>();
                String externalId = group.iterator().next().externalPersonId();
                for (var source : group) {
                    // The same photo-derived ID is not proof of the same person.
                    // Same-name rows with different data remain ambiguous.
                    if (externalId == null || !externalId.equals(source.externalPersonId())
                            || normalize(source.name()).isBlank()
                            || !names.add(normalize(source.name()))) {
                        throw collision();
                    }
                }
            }

            if (legacy != null && group.stream().noneMatch(s -> matches(snapshot, legacy, s))) {
                // Never refresh a historical UUID with a different person's name.
                throw collision();
            }

            for (var source : group) {
                String fallbackKey = nameKey(snapshot, source);
                var fallback = existing.get(fallbackKey);
                boolean matchesLegacy = legacy != null && matches(snapshot, legacy, source);
                if (fallback != null && !matches(snapshot, fallback, source)) {
                    throw collision();
                }
                if (matchesLegacy && fallback != null && !legacy.getId().equals(fallback.getId())) {
                    // Two persisted UUIDs may already hold votes; do not merge them.
                    throw collision();
                }
                if (shared) {
                    // A third historical key with the same name requires explicit reconciliation.
                    // Creating another UUID here could split votes for the same person.
                    boolean otherHistoricalKey = existing.values().stream().anyMatch(c ->
                            !Objects.equals(c.getSourceKey(), entry.getKey())
                                    && !Objects.equals(c.getSourceKey(), fallbackKey)
                                    && matches(snapshot, c, source));
                    if (otherHistoricalKey) {
                        throw collision();
                    }
                }
                if (matchesLegacy) {
                    resolved.add(source); // Preserve the existing key and UUID.
                } else if (shared || fallback != null) {
                    resolved.add(new AwardTeamCandidateSnapshot.Candidate(
                            source.type(), fallbackKey, null, source.name(),
                            source.secondaryName(), source.sourceRole(), source.imageUrl()));
                } else {
                    resolved.add(source); // Keep existing behaviour for ordinary imports.
                }
            }
        }
        return resolved;
    }

    private static boolean matches(AwardTeamCandidateSnapshot snapshot, AwardCandidate candidate,
                                   AwardTeamCandidateSnapshot.Candidate source) {
        return candidate.getCandidateType() == AwardCandidateType.COACH
                && !candidate.isTeamCoachVoteCandidate()
                && Objects.equals(candidate.getEditionId(), snapshot.editionId())
                && candidate.getEventId() == snapshot.eventId()
                && candidate.getDivisionId() == snapshot.divisionId()
                && candidate.getCategoryId() == snapshot.categoryId()
                && Objects.equals(candidate.getTeamId(), snapshot.teamId())
                && normalize(candidate.getName()).equals(normalize(source.name()))
                && normalize(candidate.getSecondaryName()).equals(normalize(source.secondaryName()));
    }

    private static String nameKey(AwardTeamCandidateSnapshot snapshot,
                                  AwardTeamCandidateSnapshot.Candidate source) {
        // Same deterministic format as the existing no-photo fallback in AwardLiveRosterService.
        String material = snapshot.eventId() + "|" + snapshot.teamId() + "|COACH|name:"
                + normalize(source.name()) + "|secondary:" + normalize(source.secondaryName());
        return UUID.nameUUIDFromBytes(material.getBytes(StandardCharsets.UTF_8)).toString();
    }

    private static String normalize(String value) {
        return Normalizer.normalize(value == null ? "" : value, Normalizer.Form.NFD)
                .replaceAll("\\p{M}", "")
                .toLowerCase(Locale.ROOT)
                .replaceAll("[^\\p{L}\\p{N}]+", " ")
                .replaceAll("\\s+", " ")
                .trim();
    }

    private static RuntimeException collision() {
        return Errors.conflict("AWARD_CANDIDATE_IDENTITY_COLLISION",
                "Identidade ambígua na comissão técnica. A importação foi interrompida para preservar os votos.");
    }
}
