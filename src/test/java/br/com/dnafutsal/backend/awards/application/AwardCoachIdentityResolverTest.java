package br.com.dnafutsal.backend.awards.application;

import br.com.dnafutsal.backend.awards.domain.AwardCandidate;
import br.com.dnafutsal.backend.awards.domain.AwardCandidateType;
import br.com.dnafutsal.backend.awards.domain.AwardCandidateSource;
import br.com.dnafutsal.backend.awards.infrastructure.AwardCandidateRepository;
import br.com.dnafutsal.backend.common.BusinessException;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.Clock;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class AwardCoachIdentityResolverTest {
    private final UUID editionId = UUID.randomUUID();
    private final String legacyKey = UUID.randomUUID().toString();

    private AwardTeamCandidateSnapshot.Candidate coach(String name) {
        return new AwardTeamCandidateSnapshot.Candidate(AwardCandidateType.COACH,
                legacyKey, "sem-foto", name, null, "Técnico", "https://example.org/sem-foto.png");
    }

    private AwardTeamCandidateSnapshot snapshot(AwardTeamCandidateSnapshot.Candidate... rows) {
        return new AwardTeamCandidateSnapshot(editionId, 909L, 3L, 2L, "12272", "Equipe", null,
                List.of(rows));
    }

    private AwardCandidate persisted(AwardTeamCandidateSnapshot.Candidate row) {
        return AwardCandidate.imported(editionId, row.type(), row.externalPersonId(), row.name(),
                row.secondaryName(), row.sourceRole(), row.sourceKey(), 909L, 3L, 2L,
                "12272", "Equipe", null, row.imageUrl(), Instant.EPOCH);
    }

    @Test
    void identicalRowsAreCollapsed() {
        var row = coach("Carlos Silva");
        assertEquals(List.of(row), AwardCoachIdentityResolver.resolve(snapshot(row, row), Map.of()));
    }

    @Test
    void differentNamesSharingPhotoGetDistinctStableKeysEvenAfterReordering() {
        var a = coach("Carlos Silva");
        var b = coach("Marcos Souza");
        var first = AwardCoachIdentityResolver.resolve(snapshot(a, b), Map.of());
        var second = AwardCoachIdentityResolver.resolve(snapshot(b, a), Map.of());
        assertEquals(2, first.size());
        assertNotEquals(first.get(0).sourceKey(), first.get(1).sourceKey());
        assertNotEquals(legacyKey, first.get(0).sourceKey());
        assertTrue(first.stream().allMatch(row -> row.externalPersonId() == null));
        assertEquals(first.get(0), second.get(1));
        assertEquals(first.get(1), second.get(0));
    }

    @Test
    void existingLegacyCandidateKeepsItsKeyAndOtherCoachReceivesNewKey() {
        var a = coach("Carlos Silva");
        var b = coach("Marcos Souza");
        var historical = persisted(a);
        var result = AwardCoachIdentityResolver.resolve(snapshot(b, a), Map.of(legacyKey, historical));
        assertEquals(legacyKey, result.get(1).sourceKey());
        assertNotEquals(legacyKey, result.get(0).sourceKey());
        assertEquals("Carlos Silva", historical.getName());
    }

    @Test
    void fallbackIsReusedWhenSharedPhotoGroupBecomesSingleton() {
        var a = coach("Carlos Silva");
        var b = coach("Marcos Souza");
        var first = AwardCoachIdentityResolver.resolve(snapshot(a, b), Map.of());
        var stored = first.stream().map(this::persisted)
                .collect(Collectors.toMap(AwardCandidate::getSourceKey, Function.identity()));
        var next = AwardCoachIdentityResolver.resolve(snapshot(b), stored);
        assertEquals(List.of(first.get(1)), next);
    }

    @Test
    void sameNormalizedNameWithDifferentPayloadRemainsAmbiguous() {
        var a = coach("Carlos Silva");
        var b = coach("CARLOS SILVA");
        assertThrows(BusinessException.class,
                () -> AwardCoachIdentityResolver.resolve(snapshot(a, b), Map.of()));
    }

    @Test
    void legacyKeyCannotBeReassignedToAnotherPerson() {
        var historical = persisted(coach("Carlos Silva"));
        assertThrows(BusinessException.class, () -> AwardCoachIdentityResolver.resolve(
                snapshot(coach("Marcos Souza")), Map.of(legacyKey, historical)));
    }

    @Test
    void writerPreservesExistingCandidateUuidAndDoesNotDeactivateIt() {
        var original = persisted(coach("Carlos Silva"));
        UUID originalId = original.getId();
        var repository = mock(AwardCandidateRepository.class);
        when(repository.findByEditionIdAndEventIdAndTeamIdAndSource(
                editionId, 909L, "12272", AwardCandidateSource.SCRAPER))
                .thenReturn(List.of(original));
        var writer = new AwardCandidateSnapshotWriter(repository, Clock.fixed(Instant.EPOCH, ZoneOffset.UTC));
        var result = writer.write(snapshot(coach("Marcos Souza"), coach("Carlos Silva")),
                AwardCandidateType.COACH, true);
        assertEquals(1, result.created());
        assertEquals(1, result.updated());
        assertEquals(0, result.deactivated());
        assertEquals(2, result.candidates().size());
        assertEquals(originalId, result.candidates().stream()
                .filter(candidate -> candidate.getName().equals("Carlos Silva"))
                .findFirst().orElseThrow().getId());
        assertTrue(original.isActive());
        verify(repository).flush();
    }

    @Test
    void syntheticTeamVoteIsNotChanged() {
        var team = new AwardTeamCandidateSnapshot.Candidate(AwardCandidateType.COACH,
                "team-key", null, "Equipe", null, AwardCandidate.TEAM_COACH_VOTE_ROLE, null);
        assertEquals(List.of(team), AwardCoachIdentityResolver.resolve(snapshot(team), Map.of()));
    }
}
