package br.com.dnafutsal.backend.awards.application;

import br.com.dnafutsal.backend.awards.api.*;
import br.com.dnafutsal.backend.awards.domain.*;
import br.com.dnafutsal.backend.awards.infrastructure.*;
import br.com.dnafutsal.backend.common.Errors;
import br.com.dnafutsal.backend.identity.domain.*;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.util.*;
import java.util.stream.Collectors;

@Service
public class AwardPopularReadinessService {
    private final AwardEditionRepository editions;
    private final AwardPreVoteQueryRepository queries;
    private final AwardPreVoteScoreRepository scores;
    private final AwardRegistrationRepository registrations;
    private final AwardPopularVotingFinalistRepository finalists;
    private final AwardActiveAdministratorRepository users;
    private final AwardPreVoteTieDecisionRepository tieDecisions;

    public AwardPopularReadinessService(AwardEditionRepository editions, AwardPreVoteQueryRepository queries,
            AwardPreVoteScoreRepository scores, AwardRegistrationRepository registrations,
            AwardPopularVotingFinalistRepository finalists, AwardActiveAdministratorRepository users,
            AwardPreVoteTieDecisionRepository tieDecisions) {
        this.editions = editions;
        this.queries = queries;
        this.scores = scores;
        this.registrations = registrations;
        this.finalists = finalists;
        this.users = users;
        this.tieDecisions = tieDecisions;
    }

    @Transactional(readOnly = true)
    public AwardPopularReadinessResponse assess(UUID editionId, AwardPopularContext context) {
        AwardEdition edition = editions.findById(editionId).orElseThrow(() ->
                Errors.notFound("AWARD_EDITION_NOT_FOUND", "Edição não encontrada."));
        List<UserAccount> activeAdmins = users.findByRoleAndStatusOrderByNameAsc(UserRole.ADMIN, UserStatus.ACTIVE);
        List<AwardRegistrationEntry> approved = queries.findApproved(editionId, context.eventId(),
                context.divisionId(), context.categoryId(), context.gender(), context.contestCategory());
        long pending = queries.countPending(editionId, context.eventId(),
                context.divisionId(), context.categoryId(), context.gender(), context.contestCategory());
        Map<UUID, AwardRegistration> byRegistration = registrations.findAllById(
                approved.stream().map(AwardRegistrationEntry::getRegistrationId).distinct().toList())
                .stream().collect(Collectors.toMap(AwardRegistration::getId, r -> r));
        Map<UUID, Set<UUID>> voters = new HashMap<>();
        Map<UUID, Long> sums = new HashMap<>();
        if (!approved.isEmpty()) {
            Map<UUID, AwardRegistrationEntry> byEntry = approved.stream()
                    .collect(Collectors.toMap(AwardRegistrationEntry::getId, e -> e));
            Set<UUID> eligibleAdmins = activeAdmins.stream().map(UserAccount::getId).collect(Collectors.toSet());
            for (AwardPreVoteScore score : scores.findByEntryIdIn(byEntry.keySet())) {
                AwardRegistrationEntry entry = byEntry.get(score.getEntryId());
                if (entry != null && entry.getReviewedAt() != null
                        && entry.getReviewedAt().equals(score.getApprovalAt())
                        && eligibleAdmins.contains(score.getAdminUserId())) {
                    voters.computeIfAbsent(entry.getId(), key -> new HashSet<>()).add(score.getAdminUserId());
                    sums.merge(entry.getId(), (long) score.getScore(), Long::sum);
                }
            }
        }
        boolean fourAllowed = finalists.allowsFourFinalists(editionId, context.eventId(), context.divisionId(),
                context.categoryId(), context.gender().name(), context.contestCategory().name());
        var decisionContext = new AwardPreVoteContextRequest(context.eventId(), context.divisionId(),
                context.categoryId(), context.gender(), context.contestCategory());
        var decision = tieDecisions.find(editionId, decisionContext);
        boolean twoAuthorized = finalists.allowsTwoFinalists(editionId, context.eventId(), context.divisionId(),
                context.categoryId(), context.gender().name(), context.contestCategory().name());
        int target = twoAuthorized ? 2 : decision.map(AwardPreVoteTieDecisionRepository.Decision::finalistCount)
                .orElse(fourAllowed ? 4 : 3);
        List<AwardPreVoteFinalist> published = finalists.finalists(editionId, context.eventId(),
                context.divisionId(), context.categoryId(), context.gender(), context.contestCategory());
        boolean finalistsConfirmed = published.size() == target;
        for (int i = 0; i < published.size(); i++) {
            int rank = published.get(i).getRank();
            if (twoAuthorized ? (rank < 1 || rank > 4 || (i > 0 && rank <= published.get(i - 1).getRank()))
                    : rank != i + 1) finalistsConfirmed = false;
        }
        // Administrative revalidation preserves a previously homologated rank. It does not create or
        // modify jury scores. Before homologation the new approval still requires all new scores.
        Set<UUID> revalidated = finalistsConfirmed ? approved.stream()
                .filter(e -> e.getReviewedAt() != null && e.getReviewedAt().equals(e.getAdministrativeMediaRevalidatedAt()))
                .map(AwardRegistrationEntry::getId).collect(Collectors.toSet()) : Set.of();
        List<AwardMissingAdminResponse> missing = new ArrayList<>();
        for (UserAccount admin : activeAdmins) {
            List<AwardMissingVideoResponse> unscored = new ArrayList<>();
            for (AwardRegistrationEntry entry : approved) {
                if (!revalidated.contains(entry.getId()) && !voters.getOrDefault(entry.getId(), Set.of()).contains(admin.getId())) {
                    AwardRegistration registration = byRegistration.get(entry.getRegistrationId());
                    unscored.add(new AwardMissingVideoResponse(entry.getId(),
                            registration == null ? "Inscrição indisponível" : registration.getAthleteName(),
                            registration == null ? 0 : registration.getRegistrationNumber()));
                }
            }
            if (!unscored.isEmpty()) missing.add(new AwardMissingAdminResponse(
                    admin.getId(), admin.getName(), admin.getEmail(), unscored));
        }
        List<String> blockers = new ArrayList<>();
        if (!published.isEmpty() && !finalistsConfirmed) {
            // Nunca reescrever uma classificacao ja homologada, sobretudo se houve votos.
            blockers.add("FINALISTAS_PUBLICADOS_DIVERGENTES");
        }
        if (edition.isRegistrationsOpen()) blockers.add("INSCRICOES_ABERTAS");
        if (pending > 0) blockers.add("REVISOES_PENDENTES");
        if (approved.size() < target) blockers.add(target == 2 ? "MENOS_DE_DOIS_VIDEOS_APROVADOS"
                : target == 4 ? "MENOS_DE_QUATRO_VIDEOS_APROVADOS" : "MENOS_DE_TRES_VIDEOS_APROVADOS");
        if (activeAdmins.isEmpty()) blockers.add("NENHUM_ADMIN_ATIVO");
        if (!missing.isEmpty()) blockers.add("NOTAS_PENDENTES");
        if (!twoAuthorized && revalidated.isEmpty() && missing.isEmpty() && !approved.isEmpty() && activeAdmins.size() > 0 && approved.size() > 3) {
            List<AwardRegistrationEntry> ranking = new ArrayList<>(approved);
            ranking.sort((a, b) -> {
                long sa = sums.getOrDefault(a.getId(), 0L);
                long sb = sums.getOrDefault(b.getId(), 0L);
                int c = Long.compare(sb, sa); // Mesmo número de jurados em todos os vídeos.
                return c == 0 ? a.getId().compareTo(b.getId()) : c;
            });
            boolean tiedAtThird = sums.getOrDefault(ranking.get(2).getId(), 0L).equals(
                    sums.getOrDefault(ranking.get(3).getId(), 0L));
            if (decision.isPresent() && !finalistsConfirmed) {
                List<AwardTieDecisionPolicy.Candidate> ranked = ranking.stream()
                        .map(e -> new AwardTieDecisionPolicy.Candidate(
                                e.getId(), sums.getOrDefault(e.getId(), 0L), activeAdmins.size()))
                        .toList();
                if (AwardTieDecisionPolicy.select(ranked, target,
                        decision.get().entries()).isEmpty()) {
                    blockers.add("DECISAO_DE_EMPATE_INVALIDA");
                }
            } else if (tiedAtThird && !fourAllowed && decision.isEmpty()) {
                blockers.add("EMPATE_NO_CORTE_TOP3");
            }
            if (fourAllowed && decision.isEmpty() && !finalistsConfirmed) {
                List<UUID> chosen = finalists.selectedFourFinalists(editionId);
                boolean exactlyTripleTie = ranking.size() >= 5 && tiedAtThird
                        && sums.getOrDefault(ranking.get(3).getId(), 0L).equals(
                           sums.getOrDefault(ranking.get(4).getId(), 0L))
                        && (ranking.size() == 5 || !sums.getOrDefault(ranking.get(4).getId(), 0L).equals(
                           sums.getOrDefault(ranking.get(5).getId(), 0L)));
                boolean valid = exactlyTripleTie && chosen.size() == 4
                        && chosen.get(0).equals(ranking.get(0).getId())
                        && chosen.get(1).equals(ranking.get(1).getId())
                        && !chosen.get(2).equals(chosen.get(3));
                if (valid) {
                    Set<UUID> tied = Set.of(ranking.get(2).getId(),
                            ranking.get(3).getId(), ranking.get(4).getId());
                    valid = tied.contains(chosen.get(2)) && tied.contains(chosen.get(3));
                }
                if (!valid) blockers.add("DESEMPATE_ADMINISTRATIVO_INVALIDO");
            }
        }
        return new AwardPopularReadinessResponse(context, approved.size(), pending, activeAdmins.size(),
                finalistsConfirmed, edition.isRegistrationsOpen(), blockers.isEmpty(),
                List.copyOf(blockers), List.copyOf(missing));
    }
}
