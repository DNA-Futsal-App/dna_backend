package br.com.dnafutsal.backend.awards.api;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import java.time.Instant;

public record AwardPopularResumeRequest(@NotNull @Valid AwardPopularContext context,
        @NotNull Mode mode, Instant newClosesAt, boolean allowTwoFinalists) {
    public AwardPopularResumeRequest(AwardPopularContext context, Mode mode, Instant newClosesAt) {
        this(context, mode, newClosesAt, false);
    }
    public enum Mode { KEEP, EXTEND }
}
