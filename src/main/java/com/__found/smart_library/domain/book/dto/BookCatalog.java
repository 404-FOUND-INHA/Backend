package com.__found.smart_library.domain.book.dto;

import com.__found.smart_library.domain.book.entity.LifecycleStatus;
import com.__found.smart_library.domain.book.entity.LoanStatus;
import com.__found.smart_library.global.response.PageResponse;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Pattern;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

public record BookCatalog(Counts counts, PageResponse<Item> books) {
    public enum View { ALL, CANDIDATE, CONFIRMED }
    public enum Sort { RECENT, TITLE, CALL_NUMBER, YEAR }

    public record Filter(String keyword, String zone, Integer floorNo, Long shelfId, Boolean unassigned,
                         LifecycleStatus lifecycleStatus, LoanStatus loanStatus, @Pattern(regexp = "[0-9]") String category,
                         @Min(1) @Max(9999) Integer fromYear, @Min(1) @Max(9999) Integer toYear) {}

    public record Statistics(Counts counts, List<Distribution> statuses, List<Distribution> loans, List<Room> rooms) {}
    public record Distribution(String status, long count) {}
    public record Room(String zone, Integer floorNo, Long shelfId, String shelfCode, long count) {}

    public record Counts(long total, long candidates, long confirmed, LocalDateTime evaluatedAt) {
        public long sizeOf(View view) {
            return switch (view) {
                case ALL -> total;
                case CANDIDATE -> candidates;
                case CONFIRMED -> confirmed;
            };
        }
    }

    public record Item(Long id, String title, String registrationNo, String callNumberRaw, String copyNumber,
                       String lifecycleStatus, String loanStatus, Integer publishedYear, String shelfCode, String disposal) {}

    public record Inspection(Long sessionId, String sessionName, LocalDateTime inspectedAt, String shelfCode,
                             String result, BigDecimal finalScore, LocalDateTime evaluatedAt) {}
}
