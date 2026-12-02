package com.__found.smart_library.domain.evaluation.service;

import com.__found.smart_library.domain.book.entity.LifecycleStatus;
import com.__found.smart_library.domain.book.repository.BookRepository;
import com.__found.smart_library.domain.disposal.entity.DisposalAction;
import com.__found.smart_library.domain.disposal.repository.DisposalDecisionRepository;
import com.__found.smart_library.domain.observation.entity.ObservationAnalysisStatus;
import com.__found.smart_library.domain.observation.repository.BookObservationRepository;
import com.__found.smart_library.domain.review.entity.ReviewFinalStatus;
import com.__found.smart_library.domain.review.repository.ReviewRepository;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * 회차에서 평가할 도서. 자동 분석으로 도서가 확정된 관측(NORMAL·MISPLACED)과, 사서가 도서를 확정한 관측
 * (NORMAL·MISPLACED)의 도서이며 같은 도서가 여러 번 나와도 한 번만 돌려준다(도서 ID 순).
 *
 * <p>이미 폐기 처리된 도서는 평가 대상이 아니므로 뺀다: 도서 상태가 제적(DISPOSED)이거나, 어느 회차에서든 폐기
 * 조치(DISPOSE)가 저장된 도서. 이미 저장된 평가·조치 기록은 그대로 둔다.
 */
@Component
@RequiredArgsConstructor
public class SessionBookResolver {

    private static final List<ObservationAnalysisStatus> RESOLVED_OBSERVATIONS =
            List.of(ObservationAnalysisStatus.NORMAL, ObservationAnalysisStatus.MISPLACED);
    private static final List<ReviewFinalStatus> CONFIRMED_REVIEWS =
            List.of(ReviewFinalStatus.NORMAL, ReviewFinalStatus.MISPLACED);

    private final BookObservationRepository observationRepository;
    private final ReviewRepository reviewRepository;
    private final BookRepository bookRepository;
    private final DisposalDecisionRepository disposalDecisionRepository;

    public Set<Long> findConfirmedBookIds(Long sessionId) {
        Set<Long> bookIds = new TreeSet<>(observationRepository.findResolvedBookIds(sessionId, RESOLVED_OBSERVATIONS));
        bookIds.addAll(reviewRepository.findConfirmedBookIds(sessionId, CONFIRMED_REVIEWS));
        if (!bookIds.isEmpty()) {
            List<Long> candidates = new ArrayList<>(bookIds);
            bookIds.removeAll(bookRepository.findIdsByLifecycleStatus(candidates, LifecycleStatus.DISPOSED));
            bookIds.removeAll(disposalDecisionRepository.findBookIdsByDecision(candidates, DisposalAction.DISPOSE));
        }
        return bookIds;
    }
}
