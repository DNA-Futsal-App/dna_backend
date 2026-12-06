package br.com.dnafutsal.backend.awards.api;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import java.time.Instant;

public record AwardPopularResumeRequest(@NotNull @Valid AwardPopularContext context,
        @NotNull Mode mode, Instant newClosesAt) {
    public enum Mode { KEEP, EXTEND }
}
