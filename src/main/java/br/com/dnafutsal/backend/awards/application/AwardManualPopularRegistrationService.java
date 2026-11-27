package br.com.dnafutsal.backend.awards.application;

import br.com.dnafutsal.backend.awards.api.AwardPopularContext;
import br.com.dnafutsal.backend.awards.domain.*;
import br.com.dnafutsal.backend.awards.infrastructure.*;
import br.com.dnafutsal.backend.common.Errors;
import br.com.dnafutsal.backend.identity.application.CurrentUserService;
import br.com.dnafutsal.backend.identity.domain.UserRole;
import br.com.dnafutsal.backend.identity.domain.UserStatus;
import br.com.dnafutsal.backend.identity.infrastructure.UserAccountRepository;
import br.com.dnafutsal.backend.sports.application.SportsCatalogService;
import br.com.dnafutsal.backend.sports.domain.*;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.net.URI;
import java.time.Clock;
import java.util.*;

@Service
public class AwardManualPopularRegistrationService {
    private final AwardEditionRepository editions;
    private final AwardPreVoteEditionLockRepository locks;
    private final AwardPopularContextWindowRepository windows;
    private final AwardPreVoteFinalistRepository finalists;
    private final AwardRegistrationRepository registrations;
    private final AwardRegistrationEntryRepository entries;
    private final UserAccountRepository users;
    private final CurrentUserService currentUser;
    private final SportsCatalogService catalog;
    private final AwardCpfCipher cpfCipher;
    private final Clock clock;

    public AwardManualPopularRegistrationService(AwardEditionRepository editions,
            AwardPreVoteEditionLockRepository locks, AwardPopularContextWindowRepository windows,
            AwardPreVoteFinalistRepository finalists, AwardRegistrationRepository registrations,
            AwardRegistrationEntryRepository entries, UserAccountRepository users,
            CurrentUserService currentUser, SportsCatalogService catalog, AwardCpfCipher cpfCipher, Clock clock) {
        this.editions = editions;
        this.locks = locks;
        this.windows = windows;
        this.finalists = finalists;
        this.registrations = registrations;
        this.entries = entries;
        this.users = users;
        this.currentUser = currentUser;
        this.catalog = catalog;
        this.cpfCipher = cpfCipher;
        this.clock = clock;
    }

    public record Request(@NotNull @Valid AwardPopularContext context,
            @NotBlank @Email @Size(max = 254) String representativeEmail,
            @Size(max = 14) String representativeCpf,
            @NotBlank @Size(max = 150) String athleteName,
            @NotBlank @Size(max = 64) String athleteInstagram,
            @NotBlank @Size(max = 100) String teamId,
            @NotBlank @Size(max = 2000) String externalUrl,
            @AssertTrue boolean confirmed) { }

    public record Result(UUID registrationId, long registrationNumber, UUID entryId) { }
    public record Eligibility(AwardRegistrationContestCategory contestCategory, String label,
                              boolean allowed, String reason) { }
    public record Options(List<TeamView> teams, List<Eligibility> modalities) { }

    private AwardEdition edition(UUID id) {
        return editions.findById(id).orElseThrow(() ->
                Errors.notFound("AWARD_EDITION_NOT_FOUND", "Edição não encontrada."));
    }

    @Transactional(readOnly = true)
    public List<CatalogItemView> divisions(UUID editionId, AwardRegistrationGender gender) {
        return catalog.divisions(edition(editionId).getSeason(), gender.catalogTitle());
    }

    @Transactional(readOnly = true)
    public List<CatalogCategoryView> categories(UUID editionId, AwardRegistrationGender gender, long divisionId) {
        var edition = edition(editionId);
        requireDivision(edition, gender, divisionId);
        return catalog.categories(edition.getSeason(), gender.catalogTitle(), divisionId);
    }

    @Transactional(readOnly = true)
    public Options options(UUID editionId, long eventId, long divisionId, long categoryId,
                           AwardRegistrationGender gender) {
        var edition = edition(editionId);
        requireDivision(edition, gender, divisionId);
        requireCategory(edition, gender, divisionId, categoryId, eventId);
        var modalities = Arrays.stream(AwardRegistrationContestCategory.values()).map(contest -> {
            String reason = blocker(editionId, new AwardPopularContext(eventId, divisionId, categoryId, gender, contest));
            return new Eligibility(contest, contest.label(), reason == null, reason);
        }).toList();
        return new Options(catalog.teams(eventId), modalities);
    }

    @Transactional
    public Result register(UUID editionId, Request request) {
        UUID adminId = currentUser.userId();
        if (users.findById(adminId).filter(u -> u.getRole() == UserRole.ADMIN).isEmpty()) {
            throw Errors.forbidden("AWARD_ADMIN_REQUIRED", "Somente administradores podem cadastrar atletas.");
        }
        // Same lock used by individual/batch scheduling and pre-vote finalization.
        var edition = locks.lockEdition(editionId).orElseThrow(() ->
                Errors.notFound("AWARD_EDITION_NOT_FOUND", "Edição não encontrada."));
        var context = request.context();
        String reason = blocker(editionId, context);
        if (reason != null) throw Errors.conflict("AWARD_MANUAL_REGISTRATION_LOCKED", reason);
        if (!request.confirmed()) throw Errors.badRequest("AWARD_MANUAL_CONFIRMATION_REQUIRED",
                "Confirme a autorização do responsável e a revisão do vídeo.");

        var division = requireDivision(edition, context.gender(), context.divisionId());
        var category = requireCategory(edition, context.gender(), context.divisionId(), context.categoryId(), context.eventId());
        var team = catalog.teams(context.eventId()).stream().filter(t -> t.id().equals(request.teamId())).findFirst()
                .orElseThrow(() -> Errors.badRequest("AWARD_TEAM_INVALID", "Time inválido para esta categoria."));
        String url = validateUrl(request.externalUrl());
        String instagram = request.athleteInstagram().trim();
        String normalized = normalizeInstagram(instagram);
        if (!normalized.matches("[a-z0-9._]{1,30}")) {
            throw Errors.badRequest("AWARD_INSTAGRAM_INVALID", "Informe um usuário válido do Instagram do atleta.");
        }
        var owner = users.findByEmail(request.representativeEmail().trim().toLowerCase(Locale.ROOT))
                .filter(u -> u.getStatus() == UserStatus.ACTIVE && u.getRole() != UserRole.ADMIN)
                .orElseThrow(() -> Errors.badRequest("AWARD_REPRESENTATIVE_UNAVAILABLE",
                        "O responsável precisa possuir uma conta ativa não administrativa."));
        String profileInstagram = normalizeInstagram(owner.getChildInstagram());
        if (!profileInstagram.isEmpty() && !profileInstagram.equals(normalized)) {
            throw Errors.conflict("AWARD_REPRESENTATIVE_INSTAGRAM_MISMATCH",
                    "O Instagram informado diverge do perfil do responsável.");
        }
        var registration = registrations.findByEditionIdAndRepresentativeUserId(editionId, owner.getId()).orElse(null);
        if (registration == null) {
            if (registrations.existsByEditionIdAndAthleteInstagramNormalized(editionId, normalized)) {
                throw Errors.conflict("AWARD_ATHLETE_ALREADY_REGISTERED", "Este atleta já possui inscrição na edição.");
            }
            String cpf = BrazilianCpf.normalize(request.representativeCpf());
            if (!BrazilianCpf.isValid(cpf)) throw Errors.badRequest("AWARD_CPF_INVALID",
                    "Informe o CPF válido do responsável para uma nova inscrição.");
            registration = new AwardRegistration(registrations.nextRegistrationNumber(), editionId, owner.getId(),
                    cpfCipher.encrypt(cpf), request.athleteName().trim(), instagram, normalized,
                    context.eventId(), division.id(), division.name(), category.id(), category.name(),
                    team.id(), team.name(), context.gender());
            registration.submit(clock.instant());
            registration = registrations.saveAndFlush(registration);
        } else {
            // Never submit another person's draft or change any previously submitted modality.
            if (registration.getStatus() != AwardRegistrationStatus.SUBMITTED
                    || !registration.getAthleteInstagramNormalized().equals(normalized)
                    || !registration.getAthleteName().equalsIgnoreCase(request.athleteName().trim())
                    || registration.getEventId() != context.eventId()
                    || registration.getDivisionId() != context.divisionId()
                    || registration.getCategoryId() != context.categoryId()
                    || registration.getGender() != context.gender()
                    || !registration.getTeamId().equals(team.id())) {
                throw Errors.conflict("AWARD_MANUAL_REGISTRATION_MISMATCH",
                        "Já existe uma inscrição incompatível ou não enviada para este responsável. Nenhum dado foi alterado.");
            }
            if (entries.findByRegistrationIdOrderByCreatedAtAsc(registration.getId()).stream()
                    .anyMatch(e -> e.getContestCategory() == context.contestCategory())) {
                throw Errors.conflict("AWARD_MANUAL_ENTRY_EXISTS", "O atleta já possui vídeo nesta modalidade.");
            }
        }
        var entry = new AwardRegistrationEntry(registration.getId(), context.contestCategory(),
                AwardRegistrationMediaSource.LINK, url);
        // Explicit admin review only; does NOT generate jury scores or finalist records.
        entry.approveReview(adminId, clock.instant());
        entry = entries.saveAndFlush(entry);
        return new Result(registration.getId(), registration.getRegistrationNumber(), entry.getId());
    }

    private String blocker(UUID editionId, AwardPopularContext c) {
        if (windows.findByEditionIdAndEventIdAndDivisionIdAndCategoryIdAndGenderAndContestCategory(
                editionId, c.eventId(), c.divisionId(), c.categoryId(), c.gender(), c.contestCategory()).isPresent()) {
            return "Esta modalidade já foi programada, aberta ou encerrada.";
        }
        if (finalists.existsByEditionIdAndEventIdAndDivisionIdAndCategoryIdAndGenderAndContestCategory(
                editionId, c.eventId(), c.divisionId(), c.categoryId(), c.gender(), c.contestCategory())) {
            return "Esta modalidade já possui finalistas homologados.";
        }
        return null;
    }

    private CatalogItemView requireDivision(AwardEdition edition, AwardRegistrationGender gender, long id) {
        return catalog.divisions(edition.getSeason(), gender.catalogTitle()).stream().filter(d -> d.id() == id)
                .findFirst().orElseThrow(() -> Errors.badRequest("AWARD_DIVISION_INVALID", "Divisão inválida."));
    }

    private CatalogCategoryView requireCategory(AwardEdition edition, AwardRegistrationGender gender,
                                                long divisionId, long categoryId, long eventId) {
        return catalog.categories(edition.getSeason(), gender.catalogTitle(), divisionId).stream()
                .filter(c -> c.id() == categoryId && c.eventId() == eventId).findFirst()
                .orElseThrow(() -> Errors.badRequest("AWARD_CATEGORY_INVALID", "Categoria ou campeonato inválido."));
    }

    private static String normalizeInstagram(String value) {
        if (value == null) return "";
        return value.trim().toLowerCase(Locale.ROOT).replaceFirst("^@", "");
    }

    private static String validateUrl(String value) {
        try {
            URI uri = URI.create(value.trim());
            if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null || uri.getUserInfo() != null) {
                throw new IllegalArgumentException();
            }
            return uri.toString();
        } catch (IllegalArgumentException e) {
            throw Errors.badRequest("AWARD_MEDIA_URL_INVALID", "Informe um link HTTPS válido para o vídeo.");
        }
    }
}
