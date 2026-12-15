package com.__found.smart_library.domain.observation.service;

import static com.__found.smart_library.domain.observation.entity.ObservationAnalysisStatus.NORMAL;
import static com.__found.smart_library.domain.observation.entity.ObservationAnalysisStatus.REVIEW_REQUIRED;
import static com.__found.smart_library.domain.observation.entity.ObservationAnalysisStatus.MISPLACED;
import static com.__found.smart_library.domain.observation.entity.ObservationStatusReason.SHELF_ORDER_ERROR;
import static org.assertj.core.api.Assertions.assertThat;

import com.__found.smart_library.domain.book.entity.LifecycleStatus;
import com.__found.smart_library.domain.book.repository.BookMatchInfo;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class ShelfOrderCheckTest {
    @Test
    void missingThirdBookLeavesRemainingBooksNormal() {
        var rows = classify("01", "02", "04", "05", "06", "07", "08", "09", "10");
        assertThat(rows).extracting(ObservationAnalysis::status).containsOnly(NORMAL);
    }

    @Test
    void tiedOrdersSelectOneMinimumMovePlan() {
        var rows = classify("A", "E", "C", "B", "D", "F");
        assertThat(rows).extracting(ObservationAnalysis::reason)
                .containsExactly(null, SHELF_ORDER_ERROR, SHELF_ORDER_ERROR, null, null, null);
        assertThat(rows).extracting(ObservationAnalysis::status)
                .containsExactly(NORMAL, MISPLACED, MISPLACED, NORMAL, NORMAL, NORMAL);
        assertThat(classify("1", "2", "4", "3", "5")).extracting(ObservationAnalysis::status)
                .containsExactly(NORMAL, NORMAL, MISPLACED, NORMAL, NORMAL);
    }

    @Test
    void tenRecognizedSpinesDoNotRequireReidentificationWhenOrderIsAmbiguous() {
        var rows = classify("06", "10", "07", "04", "05", "02", "01", "08", "03", "09");
        assertThat(rows).extracting(ObservationAnalysis::status).doesNotContain(REVIEW_REQUIRED);
        assertThat(rows).extracting(ObservationAnalysis::bookId)
                .containsExactly(0L, 1L, 2L, 3L, 4L, 5L, 6L, 7L, 8L, 9L);
        assertThat(rows.stream().filter(row -> row.status() == NORMAL)
                .map(row -> row.matchedBook().callNumberRaw())).containsExactly("04", "05", "08", "09");
        assertThat(rows.stream().filter(row -> row.status() == MISPLACED)).hasSize(6);
    }

    @Test
    void equalKeysNeedNoTieBreakerAndCopiesSortNumerically() {
        var rows = classify("005.133 목66파", "005.133 목66파 c.2", "005.133 목66파 c.02",
                "005.133 목66파 c.10", "005.133 문44수");
        assertThat(rows).extracting(ObservationAnalysis::status).containsOnly(NORMAL);
        var base = "005.133 목66파";
        assertThat(ShelfOrderKey.of(book(1, base, "c.10")))
                .isEqualTo(ShelfOrderKey.of(book(2, base + " c.10", null)));
        assertThat(ShelfOrderKey.ORDER.compare(ShelfOrderKey.of(book(1, base, "c.2")),
                ShelfOrderKey.of(book(2, base, "c.10")))).isNegative();
    }

    private List<ObservationAnalysis> classify(String... calls) {
        var inputs = new ArrayList<AnalysisInput>();
        var rows = new ObservationAnalysis[calls.length];
        for (int i = 0; i < calls.length; i++) {
            inputs.add(new AnalysisInput(null, 1L));
            rows[i] = ObservationAnalysis.identified(NORMAL, null, null, MatchResult.matched(book(i, calls[i], null)));
        }
        ShelfOrderCheck.apply(inputs, rows);
        return List.of(rows);
    }

    private BookMatchInfo book(long id, String call, String copy) {
        return new BookMatchInfo(id, "REG-" + id, "도서", call, null, null, copy, 1L, LifecycleStatus.NORMAL);
    }
}
