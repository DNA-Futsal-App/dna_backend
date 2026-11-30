package br.com.dnafutsal.backend.awards.application;

import br.com.dnafutsal.backend.awards.domain.AwardCandidate;
import br.com.dnafutsal.backend.awards.domain.AwardCandidateType;
import br.com.dnafutsal.backend.common.Errors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/** Resolves nominal coaches without treating a photo filename as proof of identity. */
final class AwardCoachIdentityResolver {
    private static final Logger LOG = LoggerFactory.getLogger(AwardCoachIdentityResolver.class);
    private AwardCoachIdentityResolver() { }

    static List<AwardTeamCandidateSnapshot.Candidate> resolve(
            AwardTeamCandidateSnapshot snapshot, Map<String, AwardCandidate> existing) {
        List<AwardTeamCandidateSnapshot.Candidate> resolved = new ArrayList<>();
        Map<String, List<AwardTeamCandidateSnapshot.Candidate>> byName = new LinkedHashMap<>();
        Map<String, Set<String>> namesByOriginalKey = new LinkedHashMap<>();
        for (var source : snapshot.candidates()) {
            if (source.type() != AwardCandidateType.COACH
                    || AwardCandidate.TEAM_COACH_VOTE_ROLE.equals(source.sourceRole())) {
                resolved.add(source);
                continue;
            }
            String name = normalize(source.name());
            if (name.isBlank()) throw collision(snapshot, "EMPTY_NORMALIZED_NAME");
            byName.computeIfAbsent(name, key -> new ArrayList<>()).add(source);
            namesByOriginalKey.computeIfAbsent(source.sourceKey(), key -> new HashSet<>()).add(name);
        }

        Set<String> assigned = new HashSet<>();
        for (var nameGroup : byName.entrySet()) {
            var rows = nameGroup.getValue();
            // A missing nickname is compatible with a single explicit nickname, but not two.
            Set<String> nicknames = new HashSet<>();
            rows.forEach(row -> {
                String nickname = normalize(row.secondaryName());
                if (!nickname.isBlank()) nicknames.add(nickname);
            });
            if (nicknames.size() > 1) {
                // The ballot displays only the full name; do not silently merge indistinguishable homonyms.
                throw collision(snapshot, "CONFLICTING_NICKNAMES_FOR_SAME_NAME");
            }
            Set<String> photoIds = new HashSet<>();
            rows.forEach(row -> {
                if (row.externalPersonId() != null && !row.externalPersonId().isBlank()) {
                    photoIds.add(row.externalPersonId());
                }
            });
            if (photoIds.size() > 1) {
                throw collision(snapshot, "DISTINCT_PHOTOS_FOR_SAME_NAME");
            }
            // Choose deterministic metadata; role/case/query-string differences are not new identities.
            var source = rows.stream().min(Comparator
                    .comparing((AwardTeamCandidateSnapshot.Candidate row) -> normalize(row.secondaryName()).isBlank())
                    .thenComparing(row -> row.externalPersonId() == null)
                    .thenComparing(row -> Objects.toString(row.sourceKey(), ""))
                    .thenComparing(row -> Objects.toString(row.name(), ""))
                    .thenComparing(row -> Objects.toString(row.secondaryName(), ""))
                    .thenComparing(row -> Objects.toString(row.sourceRole(), ""))
                    .thenComparing(row -> Objects.toString(row.imageUrl(), "")))
                    .orElseThrow();

            var historicalByName = existing.values().stream()
                    .filter(candidate -> sameContext(snapshot, candidate))
                    .filter(candidate -> nameGroup.getKey().equals(normalize(candidate.getName())))
                    .toList();
            var compatible = historicalByName.stream()
                    .filter(candidate -> compatibleNickname(candidate.getSecondaryName(), source.secondaryName()))
                    .toList();
            if (historicalByName.size() > 1 || compatible.size() > 1) {
                throw collision(snapshot, "MULTIPLE_HISTORICAL_UUIDS_FOR_NAME");
            }
            if (!historicalByName.isEmpty() && compatible.isEmpty()) {
                throw collision(snapshot, "HISTORICAL_NICKNAME_CONFLICT");
            }

            String key;
            AwardTeamCandidateSnapshot.Candidate selected;
            if (!compatible.isEmpty()) {
                var historical = compatible.get(0);
                key = historical.getSourceKey();
                // Retain the historical identity, even when the photo key or nickname disappeared.
                selected = new AwardTeamCandidateSnapshot.Candidate(source.type(), key,
                        historical.getExternalPersonId(), historical.getName(), historical.getSecondaryName(),
                        source.sourceRole(), source.imageUrl());
            } else {
                boolean sharedPhoto = rows.stream().anyMatch(row ->
                        namesByOriginalKey.get(row.sourceKey()).size() > 1);
                boolean occupied = existing.containsKey(source.sourceKey());
                key = sharedPhoto || occupied ? nameKey(snapshot, source) : source.sourceKey();
                if (existing.containsKey(key)) {
                    throw collision(snapshot, "NAME_KEY_ALREADY_OCCUPIED");
                }
                selected = key.equals(source.sourceKey()) ? source
                        : new AwardTeamCandidateSnapshot.Candidate(source.type(), key, null,
                                source.name(), source.secondaryName(), source.sourceRole(), source.imageUrl());
            }
            if (key == null || !assigned.add(key)) {
                throw collision(snapshot, "RESOLVED_KEY_NOT_UNIQUE");
            }
            resolved.add(selected);
        }
        return resolved;
    }

    private static boolean sameContext(AwardTeamCandidateSnapshot snapshot, AwardCandidate candidate) {
        return candidate.getCandidateType() == AwardCandidateType.COACH
                && !candidate.isTeamCoachVoteCandidate()
                && Objects.equals(candidate.getEditionId(), snapshot.editionId())
                && candidate.getEventId() == snapshot.eventId()
                && candidate.getDivisionId() == snapshot.divisionId()
                && candidate.getCategoryId() == snapshot.categoryId()
                && Objects.equals(candidate.getTeamId(), snapshot.teamId());
    }

    private static boolean compatibleNickname(String left, String right) {
        String a = normalize(left);
        String b = normalize(right);
        return a.isBlank() || b.isBlank() || a.equals(b);
    }

    private static String nameKey(AwardTeamCandidateSnapshot snapshot,
                                  AwardTeamCandidateSnapshot.Candidate source) {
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

    private static RuntimeException collision(AwardTeamCandidateSnapshot snapshot, String reason) {
        LOG.warn("Coach identity conflict reason={} editionId={} eventId={} divisionId={} categoryId={} teamId={}",
                reason, snapshot.editionId(), snapshot.eventId(), snapshot.divisionId(),
                snapshot.categoryId(), snapshot.teamId());
        return Errors.conflict("AWARD_CANDIDATE_IDENTITY_COLLISION",
                "Identidade ambígua na comissão técnica (" + reason + "). Revisão necessária para preservar os votos.");
    }
}
