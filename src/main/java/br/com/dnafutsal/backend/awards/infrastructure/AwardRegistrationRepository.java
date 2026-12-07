package br.com.dnafutsal.backend.awards.infrastructure;

import br.com.dnafutsal.backend.awards.domain.AwardRegistration;
import br.com.dnafutsal.backend.awards.domain.AwardRegistrationStatus;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Optional;
import java.util.UUID;

public interface AwardRegistrationRepository
        extends JpaRepository<AwardRegistration, UUID> {

    @Query("""
            select r from AwardRegistration r
            where r.editionId = :editionId and r.adminCreatedBy is not null
              and r.status = :status and (lower(r.athleteName) like lower(concat('%', :q, '%'))
                or lower(r.athleteInstagram) like lower(concat('%', :q, '%'))
                or lower(r.teamName) like lower(concat('%', :q, '%')))
            """)
    Page<AwardRegistration> findAdministrativeForEdit(@Param("editionId") UUID editionId,
            @Param("status") AwardRegistrationStatus status, @Param("q") String q, Pageable pageable);

    // EXISTS filters before pagination and never duplicates a registration with multiple paused modalities.
    // As in statusAt(), a paused window stays PAUSED past closesAt until resumed or manually closed.
    @Query("""
            select r from AwardRegistration r
            where r.editionId = :editionId and r.adminCreatedBy is not null
              and r.status = :status and (lower(r.athleteName) like lower(concat('%', :q, '%'))
                or lower(r.athleteInstagram) like lower(concat('%', :q, '%'))
                or lower(r.teamName) like lower(concat('%', :q, '%')))
              and exists (
                    select e.id from AwardRegistrationEntry e
                    where e.registrationId = r.id and exists (
                        select w.id from AwardPopularContextWindow w
                        where w.editionId = r.editionId
                          and w.eventId = r.eventId
                          and w.divisionId = r.divisionId
                          and w.categoryId = r.categoryId
                          and w.gender = r.gender
                          and w.contestCategory = e.contestCategory
                          and w.pausedAt is not null and w.manuallyClosedAt is null
                    )
              )
            """)
    Page<AwardRegistration> findAdministrativeForEditPaused(@Param("editionId") UUID editionId,
            @Param("status") AwardRegistrationStatus status, @Param("q") String q, Pageable pageable);

    Optional<AwardRegistration> findByEditionIdAndAthleteInstagramNormalized(UUID editionId, String athleteInstagramNormalized);

    @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
    @Query("select r from AwardRegistration r where r.id = :id")
    Optional<AwardRegistration> lockById(@Param("id") UUID id);

    Optional<AwardRegistration> findByIdAndRepresentativeUserId(
            UUID id,
            UUID representativeUserId
    );

    Optional<AwardRegistration> findByEditionIdAndRepresentativeUserId(
            UUID editionId,
            UUID representativeUserId
    );

    boolean existsByEditionIdAndRepresentativeUserId(
            UUID editionId,
            UUID representativeUserId
    );

    Page<AwardRegistration> findByEditionIdAndStatus(
            UUID editionId,
            AwardRegistrationStatus status,
            Pageable pageable
    );

    @Query("""
            select registration
            from AwardRegistration registration
            where registration.editionId = :editionId
              and registration.status = :registrationStatus
              and exists (
                    select entry.id
                    from AwardRegistrationEntry entry
                    where entry.registrationId = registration.id
                      and entry.reviewStatus = :reviewStatus
              )
            """)
    Page<AwardRegistration> findAdminReviewPage(
            @Param("editionId") UUID editionId,
            @Param("registrationStatus") AwardRegistrationStatus registrationStatus,
            @Param("reviewStatus")
            br.com.dnafutsal.backend.awards.domain.AwardRegistrationReviewStatus reviewStatus,
            Pageable pageable
    );

    boolean existsByEditionIdAndAthleteInstagramNormalized(
            UUID editionId,
            String athleteInstagramNormalized
    );

    @Query(
            value = "select nextval('award_registration_number_seq')",
            nativeQuery = true
    )
    long nextRegistrationNumber();
}
