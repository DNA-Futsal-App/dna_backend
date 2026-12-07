package br.com.dnafutsal.backend.awards.api;

import br.com.dnafutsal.backend.awards.application.AwardAdministrativeRegistrationEditService;
import br.com.dnafutsal.backend.sports.domain.TeamView;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Size;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;
import java.util.List;
import java.util.UUID;

@Validated
@RestController
@RequestMapping("/api/v1/admin/awards/editions/{editionId}/popular-voting/administrative-registrations")
public class AdminAwardAdministrativeRegistrationEditController {
    private final AwardAdministrativeRegistrationEditService service;
    public AdminAwardAdministrativeRegistrationEditController(AwardAdministrativeRegistrationEditService service) {
        this.service = service;
    }
    @GetMapping
    public AwardAdministrativeRegistrationEditService.Listing list(@PathVariable UUID editionId,
            @RequestParam(defaultValue="") @Size(max=150) String q,
            @RequestParam(defaultValue="0") @Min(0) int page,
            @RequestParam(name="pausedOnly", defaultValue="false") boolean pausedOnly) {
        return service.list(editionId,q,page,pausedOnly);
    }
    @GetMapping("/{id}/teams")
    public List<TeamView> teams(@PathVariable UUID editionId, @PathVariable UUID id) {
        return service.teams(editionId,id);
    }
    @PatchMapping("/{id}")
    public AwardAdministrativeRegistrationEditService.Result edit(@PathVariable UUID editionId,
            @PathVariable UUID id, @Valid @RequestBody AwardAdministrativeRegistrationEditService.EditRequest request) {
        return service.edit(editionId,id,request);
    }
}
