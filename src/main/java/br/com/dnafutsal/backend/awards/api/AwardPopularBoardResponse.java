package br.com.dnafutsal.backend.awards.api;

import java.util.List;

public record AwardPopularBoardResponse(String status, List<AwardPopularFinalistResponse> finalists,
                                        Long totalVotes, Long windowVersion) {
    public AwardPopularBoardResponse(String status, List<AwardPopularFinalistResponse> finalists, Long totalVotes) {
        this(status, finalists, totalVotes, null);
    }
}
