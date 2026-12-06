package br.com.dnafutsal.backend.awards.api;

import br.com.dnafutsal.backend.awards.application.AwardAdminMediaReplacementService;
import br.com.dnafutsal.backend.awards.application.AwardAdminMediaReplacementService.*;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.*;
import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/admin/awards/editions/{editionId}/popular-voting/administrative-registrations/{id}/media")
public class AdminAwardMediaReplacementController {
    private final AwardAdminMediaReplacementService service;
    public AdminAwardMediaReplacementController(AwardAdminMediaReplacementService service) { this.service=service; }
    @GetMapping
    public List<Media> list(@PathVariable UUID editionId,@PathVariable UUID id) { return service.list(editionId,id); }
    @PatchMapping("/{entryId}/link")
    public Result link(@PathVariable UUID editionId,@PathVariable UUID id,@PathVariable UUID entryId,@Valid @RequestBody LinkRequest request) { return service.replaceLink(editionId,id,entryId,request); }
    @PostMapping("/{entryId}/upload")
    public Ticket upload(@PathVariable UUID editionId,@PathVariable UUID id,@PathVariable UUID entryId,@Valid @RequestBody UploadRequest request) { return service.start(editionId,id,entryId,request); }
    @PostMapping("/{entryId}/upload/{attemptId}/complete")
    public Result complete(@PathVariable UUID editionId,@PathVariable UUID id,@PathVariable UUID entryId,@PathVariable UUID attemptId) { return service.complete(editionId,id,entryId,attemptId); }
    @GetMapping("/{entryId}/upload/{attemptId}")
    public Result status(@PathVariable UUID editionId,@PathVariable UUID id,@PathVariable UUID entryId,@PathVariable UUID attemptId) { return service.status(editionId,id,entryId,attemptId); }
}
