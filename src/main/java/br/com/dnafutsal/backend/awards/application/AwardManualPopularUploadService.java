package br.com.dnafutsal.backend.awards.application;

import br.com.dnafutsal.backend.awards.api.AwardPopularContext;
import br.com.dnafutsal.backend.awards.domain.*;
import br.com.dnafutsal.backend.awards.infrastructure.*;
import br.com.dnafutsal.backend.common.Errors;
import br.com.dnafutsal.backend.config.AwardRegistrationProperties;
import br.com.dnafutsal.backend.identity.application.CurrentUserService;
import br.com.dnafutsal.backend.identity.domain.UserRole;
import br.com.dnafutsal.backend.identity.domain.UserStatus;
import br.com.dnafutsal.backend.identity.infrastructure.UserAccountRepository;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.Clock;
import java.time.Instant;
import java.util.UUID;

@Service
public class AwardManualPopularUploadService {
    private final AwardManualPopularRegistrationService manual;
    private final AwardPreVoteEditionLockRepository locks;
    private final AwardRegistrationRepository registrations;
    private final AwardRegistrationEntryRepository entries;
    private final CurrentUserService currentUser;
    private final UserAccountRepository users;
    private final AwardRegistrationProperties properties;
    private final OracleAwardVideoStorage storage;
    private final AwardVideoProcessingService processing;
    private final Clock clock;

    public AwardManualPopularUploadService(AwardManualPopularRegistrationService manual,
            AwardPreVoteEditionLockRepository locks, AwardRegistrationRepository registrations,
            AwardRegistrationEntryRepository entries, CurrentUserService currentUser,
            UserAccountRepository users, AwardRegistrationProperties properties,
            OracleAwardVideoStorage storage,
            AwardVideoProcessingService processing, Clock clock) {
        this.manual = manual;
        this.locks = locks;
        this.registrations = registrations;
        this.entries = entries;
        this.currentUser = currentUser;
        this.users = users;
        this.properties = properties;
        this.storage = storage;
        this.processing = processing;
        this.clock = clock;
    }

    public record UploadRequest(@NotNull @Valid AwardManualPopularRegistrationService.Request registration,
                                @Positive long sizeBytes, @Size(max = 120) String contentType) { }
    public record CompleteRequest(@NotNull UUID attemptId) { }
    public record Status(AwardRegistrationMediaStatus mediaStatus, AwardRegistrationReviewStatus reviewStatus) { }
    public record Start(AwardManualPopularRegistrationService.Result registration, Status status,
                        String uploadUrl, UUID attemptId, Instant expiresAt) { }

    @Transactional
    public Start start(UUID editionId, UploadRequest request) {
        requireAdmin();
        validateSize(request.sizeBytes());
        var result = manual.registerUpload(editionId, request.registration());
        var entry = entry(result.registrationId(), result.entryId());
        requireUpload(entry);
        if (entry.getReviewStatus() != AwardRegistrationReviewStatus.PENDING_REVIEW) {
            throw Errors.conflict("AWARD_CANDIDATE_ALREADY_REVIEWED", "Esta candidatura já foi analisada.");
        }
        if (entry.getMediaStatus() == AwardRegistrationMediaStatus.READY
                || entry.getMediaStatus() == AwardRegistrationMediaStatus.PROCESSING) {
            // A retry must never overwrite an already uploaded or processing video.
            return new Start(result, status(entry), null, null, null);
        }
        String oldObject = entry.getPendingObjectName();
        String oldPar = entry.getPendingParId();
        if (oldObject != null && !oldObject.startsWith("tmp/award-registration/" + result.registrationId()
                + "/" + result.entryId() + "/admin-")) {
            throw Errors.conflict("AWARD_UPLOAD_ALREADY_STARTED", "Já existe um envio iniciado pelo responsável. Não será substituído pelo administrador.");
        }
        UUID attempt = UUID.randomUUID();
        String object = objectName(result.registrationId(), result.entryId(), attempt);
        Instant expires = clock.instant().plus(properties.effectiveUploadTicketTtl());
        var ticket = storage.createWriteTicket(object, "award-admin-upload-" + attempt, expires);
        // If DB writes fail, revoke the new ticket; keep the old one until commit.
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override public void afterCompletion(int completion) {
                if (completion == STATUS_COMMITTED) {
                    storage.deleteParQuietly(oldPar);
                    storage.deleteObjectQuietly(oldObject);
                } else {
                    storage.deleteParQuietly(ticket.parId());
                    storage.deleteObjectQuietly(object);
                }
            }
        });
        entry.beginUpload(object, ticket.parId());
        entries.saveAndFlush(entry);
        return new Start(result, status(entry), ticket.uploadUrl(), attempt, ticket.expiresAt());
    }

    @Transactional
    public Status complete(UUID editionId, UUID registrationId, UUID entryId, UUID attemptId) {
        requireAdmin();
        var registration = registration(editionId, registrationId);
        locks.lockEdition(editionId).orElseThrow(() -> Errors.notFound("AWARD_EDITION_NOT_FOUND", "Edição não encontrada."));
        var entry = entry(registrationId, entryId);
        requireUpload(entry);
        String reason = manual.blockerForWrite(editionId, new AwardPopularContext(registration.getEventId(),
                registration.getDivisionId(), registration.getCategoryId(), registration.getGender(), entry.getContestCategory()));
        if (reason != null) throw Errors.conflict("AWARD_MANUAL_REGISTRATION_LOCKED", reason);
        if (entry.getMediaStatus() == AwardRegistrationMediaStatus.READY) return status(entry);
        if (entry.getReviewStatus() != AwardRegistrationReviewStatus.PENDING_REVIEW) {
            throw Errors.conflict("AWARD_CANDIDATE_ALREADY_REVIEWED", "Esta candidatura já foi analisada.");
        }
        String object = objectName(registrationId, entryId, attemptId);
        if (!object.equals(entry.getPendingObjectName())) {
            throw Errors.conflict("AWARD_UPLOAD_ATTEMPT_EXPIRED", "O envio foi substituído ou expirou. Inicie um novo upload.");
        }
        if (entry.getMediaStatus() == AwardRegistrationMediaStatus.PROCESSING) return status(entry);
        if (entry.getMediaStatus() != AwardRegistrationMediaStatus.PENDING || entry.getPendingParId() == null) {
            throw Errors.conflict("AWARD_UPLOAD_TICKET_REQUIRED", "Solicite um novo envio de vídeo.");
        }
        // Revoke write access before inspecting and processing the object.
        storage.deletePar(entry.getPendingParId());
        validateSize(storage.objectSize(object));
        entry.beginProcessing();
        entries.saveAndFlush(entry);
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override public void afterCommit() {
                processing.processAsync(registrationId, entryId, object);
            }
        });
        return status(entry);
    }

    @Transactional(readOnly = true)
    public Status status(UUID editionId, UUID registrationId, UUID entryId) {
        requireAdmin();
        registration(editionId, registrationId);
        var entry = entry(registrationId, entryId);
        requireUpload(entry);
        return status(entry);
    }

    private void requireAdmin() {
        if (users.findById(currentUser.userId()).filter(u -> u.getRole() == UserRole.ADMIN
                && u.getStatus() == UserStatus.ACTIVE).isEmpty()) {
            throw Errors.forbidden("AWARD_ADMIN_REQUIRED", "Somente administradores ativos podem enviar vídeos.");
        }
    }

    private AwardRegistration registration(UUID editionId, UUID registrationId) {
        return registrations.findById(registrationId).filter(r -> editionId.equals(r.getEditionId())
                && r.isAdministrative() && r.getStatus() == AwardRegistrationStatus.SUBMITTED).orElseThrow(() ->
                Errors.notFound("AWARD_REGISTRATION_NOT_FOUND", "Inscrição enviada não encontrada nesta edição."));
    }

    private AwardRegistrationEntry entry(UUID registrationId, UUID entryId) {
        return entries.findByIdAndRegistrationId(entryId, registrationId).orElseThrow(() ->
                Errors.notFound("AWARD_REGISTRATION_ENTRY_NOT_FOUND", "Candidatura não encontrada."));
    }

    private void requireUpload(AwardRegistrationEntry entry) {
        if (entry.getSourceType() != AwardRegistrationMediaSource.UPLOAD) {
            throw Errors.conflict("AWARD_ENTRY_NOT_UPLOAD", "Esta candidatura utiliza link externo.");
        }
    }

    private void validateSize(long size) {
        if (size <= 0 || size > properties.effectiveMaxUploadBytes()) {
            throw Errors.badRequest("AWARD_UPLOAD_SIZE_INVALID", "O vídeo está vazio ou excede o limite de "
                    + properties.effectiveMaxUploadBytes() + " bytes.");
        }
    }

    private static String objectName(UUID registrationId, UUID entryId, UUID attemptId) {
        return "tmp/award-registration/" + registrationId + "/" + entryId + "/admin-" + attemptId;
    }

    private static Status status(AwardRegistrationEntry entry) {
        return new Status(entry.getMediaStatus(), entry.getReviewStatus());
    }
}
