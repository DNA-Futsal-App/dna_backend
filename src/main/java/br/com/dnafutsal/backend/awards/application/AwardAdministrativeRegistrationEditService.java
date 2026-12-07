package br.com.dnafutsal.backend.awards.application;

import br.com.dnafutsal.backend.awards.domain.*;
import br.com.dnafutsal.backend.awards.infrastructure.*;
import br.com.dnafutsal.backend.common.Errors;
import br.com.dnafutsal.backend.identity.application.CurrentUserService;
import br.com.dnafutsal.backend.identity.domain.UserRole;
import br.com.dnafutsal.backend.identity.domain.UserStatus;
import br.com.dnafutsal.backend.identity.infrastructure.UserAccountRepository;
import br.com.dnafutsal.backend.sports.application.SportsCatalogService;
import br.com.dnafutsal.backend.sports.domain.TeamView;
import jakarta.validation.constraints.*;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.sql.Timestamp;
import java.time.Clock;
import java.util.*;

@Service
public class AwardAdministrativeRegistrationEditService {
    private final AwardPreVoteEditionLockRepository locks;
    private final AwardRegistrationRepository registrations;
    private final AwardRegistrationEntryRepository entries;
    private final AwardPopularContextWindowRepository windows;
    private final UserAccountRepository users;
    private final CurrentUserService currentUser;
    private final SportsCatalogService catalog;
    private final JdbcTemplate jdbc;
    private final Clock clock;

    public AwardAdministrativeRegistrationEditService(AwardPreVoteEditionLockRepository locks,
            AwardRegistrationRepository registrations, AwardRegistrationEntryRepository entries,
            AwardPopularContextWindowRepository windows, UserAccountRepository users,
            CurrentUserService currentUser, SportsCatalogService catalog, JdbcTemplate jdbc, Clock clock) {
        this.locks = locks; this.registrations = registrations; this.entries = entries; this.windows = windows;
        this.users = users; this.currentUser = currentUser; this.catalog = catalog; this.jdbc = jdbc; this.clock = clock;
    }

    public record EditRequest(@NotBlank @Size(max=150) String athleteName,
            @NotBlank @Size(max=64) String athleteInstagram, @NotBlank @Size(max=100) String teamId,
            @NotBlank @Size(max=500) String reason, @NotNull @PositiveOrZero Long expectedVersion,
            @AssertTrue boolean confirmed) { }
    public record Modality(String label, String status, long votes) { }
    public record Item(UUID id, long registrationNumber, String athleteName, String athleteInstagram,
            String teamId, String teamName, String divisionName, String categoryName,
            long version, List<Modality> modalities, boolean editable) { }
    public record Listing(List<Item> items, int totalPages) { }
    public record Result(long deletedVotes, int pausedWindows, boolean changed) { }

    private UUID admin() {
        UUID id = currentUser.userId();
        if (users.findById(id).filter(u -> u.getRole() == UserRole.ADMIN && u.getStatus() == UserStatus.ACTIVE).isEmpty()) {
            throw Errors.forbidden("AWARD_ADMIN_REQUIRED", "Somente administradores ativos podem editar inscrições administrativas.");
        }
        return id;
    }
    private AwardRegistration requireRegistration(UUID editionId, UUID id, boolean lock) {
        return (lock ? registrations.lockById(id) : registrations.findById(id))
                .filter(r -> editionId.equals(r.getEditionId()) && r.isAdministrative()
                        && r.getStatus() == AwardRegistrationStatus.SUBMITTED)
                .orElseThrow(() -> Errors.notFound("AWARD_ADMIN_REGISTRATION_NOT_FOUND", "Inscrição administrativa não encontrada nesta edição."));
    }
    private Optional<AwardPopularContextWindow> window(AwardRegistration r, AwardRegistrationEntry e, boolean lock) {
        if (lock) return windows.lockForClose(r.getEditionId(), r.getEventId(), r.getDivisionId(),
                r.getCategoryId(), r.getGender(), e.getContestCategory());
        return windows.findByEditionIdAndEventIdAndDivisionIdAndCategoryIdAndGenderAndContestCategory(
                r.getEditionId(), r.getEventId(), r.getDivisionId(), r.getCategoryId(), r.getGender(), e.getContestCategory());
    }
    private long count(UUID editionId, UUID entryId) {
        Long total = jdbc.queryForObject("SELECT count(*) FROM award_popular_votes WHERE edition_id = ? AND entry_id = ?",
                Long.class, editionId, entryId);
        return total == null ? 0 : total;
    }
    private Item item(AwardRegistration r) {
        var now = clock.instant();
        var modalities = entries.findByRegistrationIdOrderByCreatedAtAsc(r.getId()).stream().map(e ->
                new Modality(e.getContestCategory().label(), window(r,e,false).map(w -> w.statusAt(now)).orElse("NOT_SCHEDULED"),
                        count(r.getEditionId(), e.getId()))).toList();
        return new Item(r.getId(), r.getRegistrationNumber(), r.getAthleteName(), r.getAthleteInstagram(),
                r.getTeamId(), r.getTeamName(), r.getDivisionName(), r.getCategoryName(), r.getVersion(), modalities,
                !modalities.isEmpty() && modalities.stream().noneMatch(m -> "CLOSED".equals(m.status())));
    }
    @Transactional(readOnly = true)
    public Listing list(UUID editionId, String q, int page) {
        return list(editionId, q, page, false);
    }
    @Transactional(readOnly = true)
    public Listing list(UUID editionId, String q, int page, boolean pausedOnly) {
        admin();
        var pageable = PageRequest.of(page, 10, Sort.by("athleteName", "id"));
        var rows = pausedOnly
                ? registrations.findAdministrativeForEditPaused(editionId, AwardRegistrationStatus.SUBMITTED,
                        q.trim(), pageable)
                : registrations.findAdministrativeForEdit(editionId, AwardRegistrationStatus.SUBMITTED,
                        q.trim(), pageable);
        return new Listing(rows.map(this::item).getContent(), rows.getTotalPages());
    }
    @Transactional(readOnly = true)
    public List<TeamView> teams(UUID editionId, UUID id) {
        admin();
        return catalog.teams(requireRegistration(editionId,id,false).getEventId());
    }
    @Transactional
    public Result edit(UUID editionId, UUID id, EditRequest request) {
        UUID adminId = admin();
        locks.lockEdition(editionId).orElseThrow(() -> Errors.notFound("AWARD_EDITION_NOT_FOUND", "Edição não encontrada."));
        var r = requireRegistration(editionId,id,true);
        if (!request.confirmed()) throw Errors.badRequest("AWARD_EDIT_CONFIRMATION_REQUIRED", "Confirme a exclusão dos votos.");
        if (request.expectedVersion() == null || r.getVersion() != request.expectedVersion()) {
            throw Errors.conflict("AWARD_EDIT_STALE", "Esta inscrição foi alterada. Atualize a lista antes de editar.");
        }
        String name = request.athleteName().trim();
        String instagram = request.athleteInstagram().trim();
        String normalized = instagram.toLowerCase(Locale.ROOT).replaceFirst("^@", "");
        if (name.isBlank() || !normalized.matches("[a-z0-9._]{1,30}")) {
            throw Errors.badRequest("AWARD_EDIT_INVALID", "Informe nome e Instagram válidos.");
        }
        if (registrations.findByEditionIdAndAthleteInstagramNormalized(editionId, normalized)
                .filter(other -> !other.getId().equals(id)).isPresent()) {
            throw Errors.conflict("AWARD_INSTAGRAM_ALREADY_USED", "Instagram já utilizado nesta edição.");
        }
        var team = catalog.teams(r.getEventId()).stream().filter(t -> t.id().equals(request.teamId())).findFirst()
                .orElseThrow(() -> Errors.badRequest("AWARD_TEAM_INVALID", "Time inválido para esta categoria."));
        if (name.equals(r.getAthleteName()) && instagram.equals(r.getAthleteInstagram()) && team.id().equals(r.getTeamId())
                && team.name().equals(r.getTeamName())) return new Result(0,0,false);
        var affected = entries.findByRegistrationIdOrderByCreatedAtAsc(id).stream()
                .sorted(Comparator.comparing(AwardRegistrationEntry::getContestCategory)).toList();
        if (affected.isEmpty()) throw Errors.conflict("AWARD_EDIT_NO_ENTRIES", "Inscrição sem modalidades.");
        // Mesmo lock de janela empregado pela gravação de votos (PESSIMISTIC_READ vs WRITE).
        var locked = affected.stream().map(e -> window(r,e,true)).flatMap(Optional::stream).toList();
        var now = clock.instant();
        if (locked.stream().anyMatch(w -> "CLOSED".equals(w.statusAt(now)))) {
            throw Errors.conflict("AWARD_EDIT_CLOSED_CONTEXT", "A inscrição possui uma modalidade encerrada. Não é possível alterar seu histórico.");
        }
        int paused = 0;
        for (var w : locked) {
            if (w.isOpen(now)) { w.pause(now); paused++; }
        }
        // A edição é compartilhada pelas modalidades; nunca toca em votos de outros candidatos.
        long removed = 0;
        for (var e : affected) {
            removed += jdbc.update("DELETE FROM award_popular_votes WHERE edition_id = ? AND entry_id = ?", editionId, e.getId());
        }
        jdbc.update("""
                INSERT INTO award_admin_registration_edit_audit
                (id, edition_id, registration_id, admin_user_id, changed_at, reason,
                 previous_name, new_name, previous_instagram, new_instagram, previous_team_id,
                 new_team_id, deleted_votes, paused_windows)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """, UUID.randomUUID(), editionId, id, adminId, Timestamp.from(now), request.reason().trim(),
                r.getAthleteName(), name, r.getAthleteInstagram(), instagram, r.getTeamId(), team.id(), removed, paused);
        r.editAdministrativeIdentity(name, instagram, normalized, team.id(), team.name());
        registrations.saveAndFlush(r);
        return new Result(removed,paused,true);
    }
}
