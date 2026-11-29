package br.com.dnafutsal.backend.awards.api;

import br.com.dnafutsal.backend.awards.application.AwardManualPopularRegistrationService;
import br.com.dnafutsal.backend.awards.application.AwardManualPopularUploadService;
import br.com.dnafutsal.backend.awards.domain.AwardRegistrationGender;
import br.com.dnafutsal.backend.sports.domain.CatalogCategoryView;
import br.com.dnafutsal.backend.sports.domain.CatalogItemView;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import org.springframework.http.HttpStatus;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.UUID;

@Validated
@RestController
@RequestMapping("/api/v1/admin/awards/editions/{editionId}/popular-voting/manual-registration")
public class AdminAwardManualPopularRegistrationController {
    private final AwardManualPopularRegistrationService service;
    private final AwardManualPopularUploadService uploads;

    public AdminAwardManualPopularRegistrationController(AwardManualPopularRegistrationService service,
                                                       AwardManualPopularUploadService uploads) {
        this.service = service;
        this.uploads = uploads;
    }

    @PostMapping("/upload")
    public AwardManualPopularUploadService.Start startUpload(@PathVariable UUID editionId,
            @Valid @RequestBody AwardManualPopularUploadService.UploadRequest request) {
        return uploads.start(editionId, request);
    }

    @PostMapping("/{registrationId}/entries/{entryId}/complete-upload")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public AwardManualPopularUploadService.Status completeUpload(@PathVariable UUID editionId,
            @PathVariable UUID registrationId, @PathVariable UUID entryId,
            @Valid @RequestBody AwardManualPopularUploadService.CompleteRequest request) {
        return uploads.complete(editionId, registrationId, entryId, request.attemptId());
    }

    @GetMapping("/{registrationId}/entries/{entryId}/upload-status")
    public AwardManualPopularUploadService.Status uploadStatus(@PathVariable UUID editionId,
            @PathVariable UUID registrationId, @PathVariable UUID entryId) {
        return uploads.status(editionId, registrationId, entryId);
    }

    @GetMapping("/divisions")
    public List<CatalogItemView> divisions(@PathVariable UUID editionId, @RequestParam AwardRegistrationGender gender) {
        return service.divisions(editionId, gender);
    }

    @GetMapping("/categories")
    public List<CatalogCategoryView> categories(@PathVariable UUID editionId, @RequestParam AwardRegistrationGender gender,
                                               @RequestParam @Min(1) long divisionId) {
        return service.categories(editionId, gender, divisionId);
    }

    @GetMapping("/options")
    public AwardManualPopularRegistrationService.Options options(@PathVariable UUID editionId,
            @RequestParam @Min(1) long eventId, @RequestParam @Min(1) long divisionId,
            @RequestParam @Min(1) long categoryId, @RequestParam AwardRegistrationGender gender) {
        return service.options(editionId, eventId, divisionId, categoryId, gender);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public AwardManualPopularRegistrationService.Result register(@PathVariable UUID editionId,
            @Valid @RequestBody AwardManualPopularRegistrationService.Request request) {
        return service.register(editionId, request);
    }
}
