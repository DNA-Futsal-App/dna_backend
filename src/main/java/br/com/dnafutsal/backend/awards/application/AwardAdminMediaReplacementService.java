package br.com.dnafutsal.backend.awards.application;

import br.com.dnafutsal.backend.awards.domain.*;
import br.com.dnafutsal.backend.awards.infrastructure.*;
import br.com.dnafutsal.backend.common.Errors;
import br.com.dnafutsal.backend.config.AwardRegistrationProperties;
import br.com.dnafutsal.backend.identity.application.CurrentUserService;
import br.com.dnafutsal.backend.identity.domain.UserRole;
import br.com.dnafutsal.backend.identity.domain.UserStatus;
import br.com.dnafutsal.backend.identity.infrastructure.UserAccountRepository;
import jakarta.validation.constraints.*;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import org.springframework.beans.factory.annotation.Qualifier;
import java.util.concurrent.Executor;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.*;

@Service
public class AwardAdminMediaReplacementService {
    private static final org.slf4j.Logger LOG = org.slf4j.LoggerFactory.getLogger(AwardAdminMediaReplacementService.class);
    private final AwardPreVoteEditionLockRepository locks;
    private final AwardRegistrationRepository registrations;
    private final AwardRegistrationEntryRepository entries;
    private final AwardPopularContextWindowRepository windows;
    private final AwardPreVoteFinalistRepository finalists;
    private final UserAccountRepository users;
    private final CurrentUserService currentUser;
    private final AwardRegistrationProperties properties;
    private final OracleAwardVideoStorage storage;
    private final AwardVideoProcessor processor;
    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;
    private final Executor executor;
    private final Clock clock;
    private final EntityManager entityManager;

    public AwardAdminMediaReplacementService(AwardPreVoteEditionLockRepository locks,
            AwardRegistrationRepository registrations, AwardRegistrationEntryRepository entries,
            AwardPopularContextWindowRepository windows, AwardPreVoteFinalistRepository finalists,
            UserAccountRepository users, CurrentUserService currentUser, AwardRegistrationProperties properties,
            OracleAwardVideoStorage storage, AwardVideoProcessor processor, JdbcTemplate jdbc,
            TransactionTemplate tx, @Qualifier("awardVideoExecutor") Executor executor, Clock clock, EntityManager entityManager) {
        this.locks=locks; this.registrations=registrations; this.entries=entries; this.windows=windows;
        this.finalists=finalists; this.users=users; this.currentUser=currentUser; this.properties=properties;
        this.storage=storage; this.processor=processor; this.jdbc=jdbc; this.tx=tx; this.executor=executor; this.clock=clock; this.entityManager=entityManager;
    }

    public record Media(UUID entryId, String label, String sourceType, String externalUrl, String mediaStatus,
                        String status, long version, long votes, boolean editable) { }
    public record LinkRequest(@NotBlank @Size(max=2000) String externalUrl, @NotNull @PositiveOrZero Long expectedVersion,
                              @NotBlank @Size(max=500) String reason, @AssertTrue boolean confirmed) { }
    public record UploadRequest(@Positive long sizeBytes, @NotNull @PositiveOrZero Long expectedVersion,
                                @NotBlank @Size(max=500) String reason, @AssertTrue boolean confirmed) { }
    public record Ticket(UUID attemptId, String uploadUrl, Instant expiresAt) { }
    public record Result(String status, long deletedVotes, boolean paused, String message) { }
    private record Target(AwardRegistration registration, AwardRegistrationEntry entry,
                          AwardPopularContextWindow window, List<AwardPreVoteFinalist> published) { }
    private record Swap(Result result, String oldObject) { }
    private record Attempt(UUID id, UUID editionId, UUID registrationId, UUID entryId, UUID adminId,
                           long version, String reason, String object, String par, Instant expires,
                           String status, long deleted, boolean paused, String message) { }

    private UUID admin() {
        UUID id=currentUser.userId();
        requireActiveAdmin(id); return id;
    }
    private void requireActiveAdmin(UUID id) {
        if (users.findById(id).filter(u -> u.getRole()==UserRole.ADMIN && u.getStatus()==UserStatus.ACTIVE).isEmpty())
            throw Errors.forbidden("AWARD_ADMIN_REQUIRED", "Somente administradores ativos podem substituir vídeos.");
    }
    private AwardRegistration registration(UUID edition, UUID id, boolean lock) {
        return (lock?registrations.lockById(id):registrations.findById(id))
                .filter(r -> r.isAdministrative() && edition.equals(r.getEditionId()) && r.getStatus()==AwardRegistrationStatus.SUBMITTED)
                .orElseThrow(() -> Errors.notFound("AWARD_ADMIN_REGISTRATION_NOT_FOUND", "Inscrição administrativa não encontrada."));
    }
    private Target target(UUID edition, UUID id, UUID entryId, boolean lock) {
        if (lock) locks.lockEdition(edition).orElseThrow(() -> Errors.notFound("AWARD_EDITION_NOT_FOUND", "Edição não encontrada."));
        var r=registration(edition,id,lock);
        var e=entries.findByIdAndRegistrationId(entryId,id).orElseThrow(() -> Errors.notFound("AWARD_ENTRY_NOT_FOUND", "Vídeo não encontrado."));
        var w=(lock?windows.lockForClose(edition,r.getEventId(),r.getDivisionId(),r.getCategoryId(),r.getGender(),e.getContestCategory()):
                windows.findByEditionIdAndEventIdAndDivisionIdAndCategoryIdAndGenderAndContestCategory(edition,r.getEventId(),r.getDivisionId(),r.getCategoryId(),r.getGender(),e.getContestCategory())).orElse(null);
        var published=finalists.findByEditionIdAndEventIdAndDivisionIdAndCategoryIdAndGenderAndContestCategoryOrderByRankAsc(
                edition,r.getEventId(),r.getDivisionId(),r.getCategoryId(),r.getGender(),e.getContestCategory());
        return new Target(r,e,w,published);
    }
    private String status(Target t) { return t.window()==null?"NOT_SCHEDULED":t.window().statusAt(clock.instant()); }
    private boolean editable(Target t) {
        return !"CLOSED".equals(status(t)) && t.entry().getMediaStatus()!=AwardRegistrationMediaStatus.PROCESSING
                && t.entry().getPendingObjectName()==null;
    }
    private void check(Target t, long expectedVersion) {
        if (!editable(t)) throw Errors.conflict("AWARD_MEDIA_EDIT_LOCKED", "Vídeo bloqueado: votação encerrada ou envio anterior pendente.");
        if (t.entry().getVersion()!=expectedVersion) throw Errors.conflict("AWARD_MEDIA_EDIT_STALE", "O vídeo mudou. Atualize a inscrição e tente novamente.");
    }
    private long votes(UUID edition, UUID entry) {
        Long n=jdbc.queryForObject("SELECT count(*) FROM award_popular_votes WHERE edition_id=? AND entry_id=?",Long.class,edition,entry);
        return n==null?0:n;
    }
    public List<Media> list(UUID edition, UUID id) {
        admin();
        return tx.execute(s -> {
            registration(edition,id,false);
            return entries.findByRegistrationIdOrderByCreatedAtAsc(id).stream().map(e -> {
                var t=target(edition,id,e.getId(),false);
                return new Media(e.getId(),e.getContestCategory().label(),e.getSourceType().name(),e.getExternalUrl(),
                        e.getMediaStatus().name(),status(t),e.getVersion(),votes(edition,e.getId()),editable(t));
            }).toList();
        });
    }
    private static String url(String raw) {
        try {
            URI uri=URI.create(raw.trim());
            if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost()==null || uri.getUserInfo()!=null) throw new IllegalArgumentException();
            return uri.toString();
        } catch (IllegalArgumentException ex) { throw Errors.badRequest("AWARD_MEDIA_URL_INVALID", "Informe um link HTTPS válido."); }
    }
    private static void confirm(boolean confirmed, String reason) {
        if (!confirmed || reason.isBlank()) throw Errors.badRequest("AWARD_MEDIA_CONFIRMATION_REQUIRED", "Confirme a substituição e informe o motivo.");
    }
    private void size(long bytes) {
        if(bytes<=0 || bytes>properties.effectiveMaxUploadBytes()) throw Errors.badRequest("AWARD_UPLOAD_SIZE_INVALID", "Arquivo vazio ou acima do limite permitido.");
    }
    public Result replaceLink(UUID edition, UUID id, UUID entryId, LinkRequest request) {
        UUID actor=admin(); confirm(request.confirmed(),request.reason()); String link=url(request.externalUrl());
        Swap swap=tx.execute(s -> {
            var t=target(edition,id,entryId,true); check(t,request.expectedVersion());
            if(t.entry().getSourceType()==AwardRegistrationMediaSource.LINK && link.equals(t.entry().getExternalUrl()))
                return new Swap(new Result("UNCHANGED",0,false,"Link inalterado; votos preservados."),null);
            return apply(t,actor,request.reason(),link,null,null);
        });
        storage.deleteObjectQuietly(swap.oldObject()); return swap.result();
    }
    public Ticket start(UUID edition, UUID id, UUID entryId, UploadRequest request) {
        UUID actor=admin(); confirm(request.confirmed(),request.reason()); size(request.sizeBytes());
        // Validate without holding database locks while creating a remote upload ticket.
        tx.executeWithoutResult(s -> check(target(edition,id,entryId,true),request.expectedVersion()));
        UUID attempt=UUID.randomUUID();
        String object="tmp/award-registration/"+id+"/"+entryId+"/replace-"+attempt;
        var ticket=storage.createWriteTicket(object,"award-admin-replace-"+attempt,clock.instant().plus(properties.effectiveUploadTicketTtl()));
        try {
            tx.executeWithoutResult(s -> {
                check(target(edition,id,entryId,true),request.expectedVersion());
                jdbc.update("""
                    INSERT INTO award_admin_media_replacements(id,edition_id,registration_id,entry_id,admin_user_id,entry_version,reason,raw_object,par_id,expires_at,status)
                    VALUES(?,?,?,?,?,?,?,?,?,?,'PENDING')
                    """,attempt,edition,id,entryId,actor,request.expectedVersion(),request.reason().trim(),object,ticket.parId(),Timestamp.from(ticket.expiresAt()));
            });
        } catch(RuntimeException ex) { storage.deleteParQuietly(ticket.parId()); storage.deleteObjectQuietly(object); throw ex; }
        return new Ticket(attempt,ticket.uploadUrl(),ticket.expiresAt());
    }
    private Attempt attempt(UUID edition, UUID id, UUID entry, UUID attempt, UUID actor, boolean lock) {
        var found=jdbc.query("SELECT * FROM award_admin_media_replacements WHERE id=? AND edition_id=? AND registration_id=? AND entry_id=? AND admin_user_id=?"+(lock?" FOR UPDATE":""),
                (rs,n)->new Attempt(rs.getObject("id",UUID.class),rs.getObject("edition_id",UUID.class),rs.getObject("registration_id",UUID.class),
                        rs.getObject("entry_id",UUID.class),rs.getObject("admin_user_id",UUID.class),rs.getLong("entry_version"),rs.getString("reason"),
                        rs.getString("raw_object"),rs.getString("par_id"),rs.getTimestamp("expires_at").toInstant(),rs.getString("status"),
                        rs.getLong("deleted_votes"),rs.getBoolean("paused"),rs.getString("message")),attempt,edition,id,entry,actor);
        if(found.isEmpty()) throw Errors.notFound("AWARD_MEDIA_ATTEMPT_NOT_FOUND","Envio não encontrado.");
        return found.get(0);
    }
    private static Result result(Attempt a) { return new Result(a.status(),a.deleted(),a.paused(),a.message()); }
    public Result status(UUID edition, UUID id, UUID entry, UUID attempt) { return result(attempt(edition,id,entry,attempt,admin(),false)); }
    public Result complete(UUID edition, UUID id, UUID entry, UUID attemptId) {
        UUID actor=admin();
        Attempt a=tx.execute(s -> {
            var t=attempt(edition,id,entry,attemptId,actor,true);
            if(!"PENDING".equals(t.status())) return t;
            if(!clock.instant().isBefore(t.expires())) throw Errors.conflict("AWARD_MEDIA_ATTEMPT_EXPIRED","Envio expirado. Inicie outro.");
            jdbc.update("UPDATE award_admin_media_replacements SET status='PROCESSING', started_at=? WHERE id=?",Timestamp.from(clock.instant()),attemptId);
            return t;
        });
        if(!"PENDING".equals(a.status())) return result(a);
        try { executor.execute(() -> process(a)); }
        catch(RuntimeException ex) { fail(a,"Fila de processamento indisponível. Inicie outro envio."); cleanup(a); throw ex; }
        return new Result("PROCESSING",0,false,"Vídeo em processamento; o original foi preservado.");
    }
    private void process(Attempt a) {
        Path raw=null; AwardVideoProcessor.ProcessedVideo processed=null;
        String object="award-admin-replacements/"+a.editionId()+"/"+a.entryId()+"/"+a.id()+".mp4";
        boolean applied=false;
        try {
            storage.deletePar(a.par()); size(storage.objectSize(a.object()));
            raw=Files.createTempFile("dna-award-replace-",".bin"); storage.download(a.object(),raw);
            processed=processor.process(raw); storage.uploadProcessedVideo(object,processed.path());
            var ready=processed;
            Swap swap=tx.execute(s -> {
                var t=target(a.editionId(),a.registrationId(),a.entryId(),true); check(t,a.version()); requireActiveAdmin(a.adminId());
                var current=attempt(a.editionId(),a.registrationId(),a.entryId(),a.id(),a.adminId(),true);
                if(!"PROCESSING".equals(current.status())) throw Errors.conflict("AWARD_MEDIA_ATTEMPT_EXPIRED","Envio não está mais ativo.");
                var changed=apply(t,a.adminId(),a.reason(),null,object,ready);
                jdbc.update("UPDATE award_admin_media_replacements SET status='APPLIED',deleted_votes=?,paused=?,message=?,finished_at=? WHERE id=?",
                        changed.result().deletedVotes(),changed.result().paused(),changed.result().message(),Timestamp.from(clock.instant()),a.id());
                return changed;
            });
            applied=true; storage.deleteObjectQuietly(swap.oldObject());
        } catch(Exception ex) {
            LOG.warn("Administrative media replacement failed attempt={}",a.id(),ex);
            fail(a,"Não foi possível substituir o vídeo. O arquivo anterior e os votos foram preservados.");
        } finally {
            if(!applied) storage.deleteObjectQuietly(object);
            cleanup(a); if(processed!=null) AwardVideoProcessor.deleteQuietly(processed.path()); AwardVideoProcessor.deleteQuietly(raw);
        }
    }
    private void fail(Attempt a,String message) {
        jdbc.update("UPDATE award_admin_media_replacements SET status='FAILED',message=?,finished_at=? WHERE id=? AND status='PROCESSING'",
                message,Timestamp.from(clock.instant()),a.id());
    }
    @Scheduled(fixedDelay = 300000)
    public void expireAbandonedUploads() {
        // Mark atomically before cleanup; an expired worker cannot publish its output.
        var expired=jdbc.query("""
            UPDATE award_admin_media_replacements SET status='FAILED',finished_at=CURRENT_TIMESTAMP,
                message='Envio expirado. O vídeo e os votos anteriores foram preservados.'
            WHERE id IN (SELECT id FROM award_admin_media_replacements
                WHERE (status='PENDING' AND expires_at<=CURRENT_TIMESTAMP)
                   OR (status='PROCESSING' AND started_at<CURRENT_TIMESTAMP-INTERVAL '24 hours')
                ORDER BY expires_at LIMIT 100 FOR UPDATE SKIP LOCKED)
            RETURNING id,edition_id,entry_id,raw_object,par_id
            """, (rs,n)->new String[]{rs.getString("id"),rs.getString("edition_id"),rs.getString("entry_id"),rs.getString("raw_object"),rs.getString("par_id")});
        for(var row:expired) {
            storage.deleteParQuietly(row[4]); storage.deleteObjectQuietly(row[3]);
            storage.deleteObjectQuietly("award-admin-replacements/"+row[1]+"/"+row[2]+"/"+row[0]+".mp4");
        }
    }
    private void cleanup(Attempt a) { storage.deleteParQuietly(a.par()); storage.deleteObjectQuietly(a.object()); }
    private Swap apply(Target t, UUID actor, String reason, String link, String object, AwardVideoProcessor.ProcessedVideo video) {
        var e=t.entry(); var r=t.registration(); var w=t.window();
        Instant now=clock.instant().truncatedTo(ChronoUnit.MICROS);
        if(e.getReviewedAt()!=null && !now.isAfter(e.getReviewedAt())) now=e.getReviewedAt().plus(1,ChronoUnit.MICROS);
        String oldObject=e.getObjectName(), oldLink=e.getExternalUrl(), oldType=e.getSourceType().name();
        Instant oldApproval=e.getReviewedAt();
        // Recheck at the exact moment of applying, while holding the same write lock as pause/close.
        Instant transitionAt=clock.instant();
        if(w!=null && "CLOSED".equals(w.statusAt(transitionAt))) throw Errors.conflict("AWARD_MEDIA_EDIT_LOCKED","A votação foi encerrada.");
        boolean paused=w!=null && w.isOpen(transitionAt);
        if(paused) { w.pause(transitionAt); windows.saveAndFlush(w); }
        else if(w!=null && "SCHEDULED".equals(w.statusAt(transitionAt))) entityManager.lock(w,LockModeType.PESSIMISTIC_FORCE_INCREMENT);
        if(link!=null) e.updateExternalUrl(link);
        else { e.beginUpload(null,null); e.completeUpload(object,"video-"+e.getId()+".mp4",video.durationMs(),video.width(),video.height(),video.fileSizeBytes()); }
        e.approveReview(actor,now);
        if(!t.published().isEmpty()) e.markAdministrativeMediaRevalidation(now);
        entries.saveAndFlush(e);
        // Keep the homologated rank, but record explicit administrative approval of the new video.
        for(var f:t.published()) if(f.getEntryId().equals(e.getId())) { f.setApprovedAt(now); finalists.save(f); }
        finalists.flush();
        long removed=jdbc.update("DELETE FROM award_popular_votes WHERE edition_id=? AND entry_id=?",r.getEditionId(),e.getId());
        jdbc.update("""
            INSERT INTO award_admin_media_edit_audit(id,edition_id,registration_id,entry_id,admin_user_id,changed_at,reason,old_source,new_source,old_link,new_link,old_object,new_object,old_approved_at,new_approved_at,deleted_votes,paused)
            VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)
            """,UUID.randomUUID(),r.getEditionId(),r.getId(),e.getId(),actor,Timestamp.from(now),reason.trim(),oldType,e.getSourceType().name(),oldLink,link,oldObject,object,
                oldApproval==null?null:Timestamp.from(oldApproval),Timestamp.from(now),removed,paused);
        return new Swap(new Result("APPLIED",removed,paused,"Vídeo substituído. "+removed+" voto(s) excluído(s)."),oldObject);
    }
}
