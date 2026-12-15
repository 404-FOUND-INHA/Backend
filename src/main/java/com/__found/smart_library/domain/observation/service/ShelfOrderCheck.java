package com.__found.smart_library.domain.observation.service;

import com.__found.smart_library.domain.book.repository.BookMatchInfo;
import com.__found.smart_library.domain.observation.entity.ObservationAnalysisStatus;
import com.__found.smart_library.domain.observation.entity.ObservationStatusReason;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** 서가별 왼쪽→오른쪽 관측에서 최소 이동으로 바로잡을 수 있는 순서를 찾는다. */
final class ShelfOrderCheck {
    private ShelfOrderCheck() {}

    private record Entry(int inputIndex, ShelfOrderKey key) {}

    static void apply(List<AnalysisInput> inputs, ObservationAnalysis[] results) {
        Map<Long, List<Entry>> byShelf = new HashMap<>();
        for (int i = 0; i < results.length; i++) {
            if (results[i].status() != ObservationAnalysisStatus.NORMAL) continue;
            BookMatchInfo book = results[i].matchedBook();
            if (book.callNumberRaw().isBlank()) continue;
            byShelf.computeIfAbsent(inputs.get(i).detectedShelfId(), ignored -> new ArrayList<>())
                    .add(new Entry(i, ShelfOrderKey.of(book)));
        }
        for (List<Entry> shelf : byShelf.values()) classify(shelf, results);
    }

    /** 같은 길이에서는 끝 청구기호가 작은 경로를 유지하고, 실제로 연결된 한 경로만 역추적한다. */
    private static void classify(List<Entry> shelf, ObservationAnalysis[] results) {
        int size = shelf.size();
        int[] tails = new int[size];
        int[] previous = new int[size];
        int length = 0;
        for (int i = 0; i < size; i++) {
            int lo = 0, hi = length;
            // 같은 청구기호는 서로 앞뒤가 바뀌어도 정상이다.
            while (lo < hi) {
                int mid = (lo + hi) >>> 1;
                if (ShelfOrderKey.ORDER.compare(shelf.get(tails[mid]).key(), shelf.get(i).key()) <= 0) {
                    lo = mid + 1;
                } else {
                    hi = mid;
                }
            }
            previous[i] = lo == 0 ? -1 : tails[lo - 1];
            tails[lo] = i;
            if (lo == length) length++;
        }
        if (length == size) return;
        // 이동 방법이 여럿이어도 도서 식별은 확정됐다. 한 가지 최소 이동안에 필요한 책만 표시한다.
        int keep = tails[length - 1];
        for (int i = size - 1; i >= 0; i--) {
            if (i == keep) {
                keep = previous[i];
            } else {
                int index = shelf.get(i).inputIndex();
                results[index] = results[index].withJudgement(ObservationAnalysisStatus.MISPLACED,
                        ObservationStatusReason.SHELF_ORDER_ERROR);
            }
        }
    }
}
