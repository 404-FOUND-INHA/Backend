package com.__found.smart_library.domain.observation.service;

import com.__found.smart_library.domain.book.repository.BookMatchInfo;
import com.__found.smart_library.domain.observation.entity.ObservationAnalysisStatus;
import com.__found.smart_library.domain.observation.entity.ObservationStatusReason;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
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

    private static void classify(List<Entry> shelf, ObservationAnalysis[] results) {
        int[] left = lengths(shelf, false);
        int longest = Arrays.stream(left).max().orElseThrow();
        if (longest == shelf.size()) return;
        int[] right = lengths(shelf, true);
        int[] choices = new int[longest + 1];
        for (int i = 0; i < shelf.size(); i++) {
            if (left[i] + right[i] - 1 == longest) choices[left[i]]++;
        }
        // 모든 최장 수열은 각 단계에서 한 권씩 보존한다. 가능한 후보가 여럿이면 어느 한 권도 단정하지 않는다.
        for (int i = 0; i < shelf.size(); i++) {
            int index = shelf.get(i).inputIndex();
            if (left[i] + right[i] - 1 < longest) {
                results[index] = results[index].withJudgement(ObservationAnalysisStatus.MISPLACED,
                        ObservationStatusReason.SHELF_ORDER_ERROR);
            } else if (choices[left[i]] > 1) {
                results[index] = results[index].withJudgement(ObservationAnalysisStatus.REVIEW_REQUIRED,
                        ObservationStatusReason.SHELF_ORDER_AMBIGUOUS);
            }
        }
    }

    /** 각 위치에서 끝나는(역방향이면 시작하는) 최장 비감소 수열의 길이. 같은 키는 함께 보존한다. */
    private static int[] lengths(List<Entry> shelf, boolean reverse) {
        int size = shelf.size();
        int[] lengths = new int[size];
        List<ShelfOrderKey> tails = new ArrayList<>();
        Comparator<ShelfOrderKey> order = reverse ? ShelfOrderKey.ORDER.reversed() : ShelfOrderKey.ORDER;
        for (int step = 0; step < size; step++) {
            int i = reverse ? size - 1 - step : step;
            ShelfOrderKey key = shelf.get(i).key();
            int lo = 0, hi = tails.size();
            while (lo < hi) {
                int mid = (lo + hi) >>> 1;
                if (order.compare(tails.get(mid), key) <= 0) lo = mid + 1;
                else hi = mid;
            }
            if (lo == tails.size()) tails.add(key);
            else tails.set(lo, key);
            lengths[i] = lo + 1;
        }
        return lengths;
    }
}
