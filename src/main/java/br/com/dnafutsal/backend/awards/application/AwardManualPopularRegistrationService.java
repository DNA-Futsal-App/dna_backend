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
    private final Clock clock;

    public AwardManualPopularRegistrationService(AwardEditionRepository editions,
            AwardPreVoteEditionLockRepository locks, AwardPopularContextWindowRepository windows,
            AwardPreVoteFinalistRepository finalists, AwardRegistrationRepository registrations,
            AwardRegistrationEntryRepository entries, UserAccountRepository users,
            CurrentUserService currentUser, SportsCatalogService catalog, Clock clock) {
        this.editions = editions;
        this.locks = locks;
        this.windows = windows;
        this.finalists = finalists;
        this.registrations = registrations;
        this.entries = entries;
        this.users = users;
        this.currentUser = currentUser;
        this.catalog = catalog;
        this.clock = clock;
    }

    public record Request(@NotNull @Valid AwardPopularContext context,
            @NotBlank @Size(max = 150) String athleteName,
            @NotBlank @Size(max = 64) String athleteInstagram,
            @NotBlank @Size(max = 100) String teamId,
            @Size(max = 2000) String externalUrl,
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
        return register(editionId, request, AwardRegistrationMediaSource.LINK);
    }

    @Transactional
    public Result registerUpload(UUID editionId, Request request) {
        return register(editionId, request, AwardRegistrationMediaSource.UPLOAD);
    }

    private Result register(UUID editionId, Request request, AwardRegistrationMediaSource source) {
        UUID adminId = currentUser.userId();
        if (users.findById(adminId).filter(u -> u.getRole() == UserRole.ADMIN && u.getStatus() == UserStatus.ACTIVE).isEmpty()) {
            throw Errors.forbidden("AWARD_ADMIN_REQUIRED", "Somente administradores podem cadastrar atletas.");
        }
        // Same lock used by individual/batch scheduling and pre-vote finalization.
        var edition = locks.lockEdition(editionId).orElseThrow(() ->
                Errors.notFound("AWARD_EDITION_NOT_FOUND", "Edição não encontrada."));
        var context = request.context();
        String reason = blockerForWrite(editionId, context);
        if (reason != null) throw Errors.conflict("AWARD_MANUAL_REGISTRATION_LOCKED", reason);
        if (!request.confirmed()) throw Errors.badRequest("AWARD_MANUAL_CONFIRMATION_REQUIRED",
                "Confirme a autorização do responsável e a revisão do vídeo.");

        var division = requireDivision(edition, context.gender(), context.divisionId());
        var category = requireCategory(edition, context.gender(), context.divisionId(), context.categoryId(), context.eventId());
        var team = catalog.teams(context.eventId()).stream().filter(t -> t.id().equals(request.teamId())).findFirst()
                .orElseThrow(() -> Errors.badRequest("AWARD_TEAM_INVALID", "Time inválido para esta categoria."));
        String url = source == AwardRegistrationMediaSource.LINK ? validateUrl(request.externalUrl()) : null;
        String instagram = request.athleteInstagram().trim();
        String normalized = normalizeInstagram(instagram);
        if (!normalized.matches("[a-z0-9._]{1,30}")) {
            throw Errors.badRequest("AWARD_INSTAGRAM_INVALID", "Informe um usuário válido do Instagram do atleta.");
        }
        var registration = registrations.findByEditionIdAndAthleteInstagramNormalized(editionId, normalized).orElse(null);
        if (registration == null) {
            registration = AwardRegistration.administrative(registrations.nextRegistrationNumber(), editionId, adminId,
                    request.athleteName().trim(), instagram, normalized,
                    context.eventId(), division.id(), division.name(), category.id(), category.name(),
                    team.id(), team.name(), context.gender());
            registration.submit(clock.instant());
            registration = registrations.saveAndFlush(registration);
        } else {
            // Never submit another person's draft or change any previously submitted modality.
            if (!registration.isAdministrative() || registration.getStatus() != AwardRegistrationStatus.SUBMITTED
                    || !registration.getAthleteInstagramNormalized().equals(normalized)
                    || !registration.getAthleteName().equalsIgnoreCase(request.athleteName().trim())
                    || registration.getEventId() != context.eventId()
                    || registration.getDivisionId() != context.divisionId()
                    || registration.getCategoryId() != context.categoryId()
                    || registration.getGender() != context.gender()
                    || !registration.getTeamId().equals(team.id())) {
                throw Errors.conflict("AWARD_MANUAL_REGISTRATION_MISMATCH",
                        "Já existe uma inscrição pública ou incompatível para este atleta. Nenhum dado foi alterado.");
            }
            var existing = entries.findByRegistrationIdOrderByCreatedAtAsc(registration.getId()).stream()
                    .filter(e -> e.getContestCategory() == context.contestCategory()).findFirst();
            if (existing.isPresent()) {
                var entry = existing.get();
                // Resume incomplete uploads without replacing approved/rejected entries or links.
                if (source == AwardRegistrationMediaSource.UPLOAD
                        && entry.getSourceType() == source
                        && entry.getReviewStatus() == AwardRegistrationReviewStatus.PENDING_REVIEW) {
                    return new Result(registration.getId(), registration.getRegistrationNumber(), entry.getId());
                }
                throw Errors.conflict("AWARD_MANUAL_ENTRY_EXISTS", "O atleta já possui vídeo nesta modalidade.");
            }
        }
        var entry = new AwardRegistrationEntry(registration.getId(), context.contestCategory(),
                source, url);
        // Uploaded media must be processed and reviewed before becoming eligible for jury scoring.
        if (source == AwardRegistrationMediaSource.LINK) entry.approveReview(adminId, clock.instant());
        entry = entries.saveAndFlush(entry);
        return new Result(registration.getId(), registration.getRegistrationNumber(), entry.getId());
    }

    String blocker(UUID editionId, AwardPopularContext c) {
        return blocker(editionId, c, windows.findByEditionIdAndEventIdAndDivisionIdAndCategoryIdAndGenderAndContestCategory(
                editionId, c.eventId(), c.divisionId(), c.categoryId(), c.gender(), c.contestCategory()));
    }

    // Call only inside a write transaction holding the edition lock.
    String blockerForWrite(UUID editionId, AwardPopularContext c) {
        return blocker(editionId, c, windows.lockForClose(
                editionId, c.eventId(), c.divisionId(), c.categoryId(), c.gender(), c.contestCategory()));
    }

    private String blocker(UUID editionId, AwardPopularContext c, Optional<AwardPopularContextWindow> window) {
        if (window.isPresent()) {
            return "PAUSED".equals(window.get().statusAt(clock.instant())) ? null
                    : "Esta modalidade já foi programada, aberta ou encerrada. Pause a votação aberta para cadastrar um atleta.";
        }
        if (finalists.existsByEditionIdAndEventIdAndDivisionIdAndCategoryIdAndGenderAndContestCategory(
                editionId, c.eventId(), c.divisionId(), c.categoryId(), c.gender(), c.contestCategory())) {
            return "Esta modalidade já possui finalistas homologados.";
        }
        return null;
    }

    // A published finalist must never be re-reviewed through the ordinary review endpoint.
    // Only a non-finalist administrative entry can be reviewed while its dispute is paused.
    boolean canReviewInPausedDispute(AwardRegistration r, AwardRegistrationEntry entry) {
        if (!r.isAdministrative() || !r.getId().equals(entry.getRegistrationId())) return false;
        var window = windows.lockForClose(r.getEditionId(), r.getEventId(), r.getDivisionId(),
                r.getCategoryId(), r.getGender(), entry.getContestCategory());
        if (window.isEmpty() || !"PAUSED".equals(window.get().statusAt(clock.instant()))) return false;
        return finalists.findByEditionIdAndEventIdAndDivisionIdAndCategoryIdAndGenderAndContestCategoryOrderByRankAsc(
                r.getEditionId(), r.getEventId(), r.getDivisionId(), r.getCategoryId(), r.getGender(),
                entry.getContestCategory()).stream().noneMatch(f -> f.getEntryId().equals(entry.getId()));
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
            if (value == null || value.isBlank()) throw new IllegalArgumentException();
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
