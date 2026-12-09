package com.__found.smart_library.domain.evaluation.service;

import com.__found.smart_library.domain.evaluation.composite.CompositeScoreCalculator;
import com.__found.smart_library.domain.evaluation.composite.CompositeScoreCalculator.AxisScore;
import com.__found.smart_library.domain.evaluation.dto.CriterionWeight;
import com.__found.smart_library.domain.evaluation.dto.EvaluationPreviewRequest;
import com.__found.smart_library.domain.evaluation.dto.EvaluationPreviewResponse;
import com.__found.smart_library.domain.evaluation.dto.EvaluationPreviewResponse.Counts;
import com.__found.smart_library.domain.evaluation.dto.EvaluationSettingsResponse;
import com.__found.smart_library.domain.evaluation.entity.BookEvaluation;
import com.__found.smart_library.domain.evaluation.entity.CriterionType;
import com.__found.smart_library.domain.evaluation.entity.EvaluationCriterionResult;
import com.__found.smart_library.domain.evaluation.entity.EvaluationType;
import com.__found.smart_library.domain.evaluation.repository.BookEvaluationRepository;
import com.__found.smart_library.domain.evaluation.repository.CompositeEvaluationRunRepository;
import com.__found.smart_library.domain.evaluation.repository.EvaluationCriterionResultRepository;
import com.__found.smart_library.domain.scan.entity.ScanSession;
import com.__found.smart_library.domain.scan.repository.ScanSessionRepository;
import com.__found.smart_library.global.exception.BusinessException;
import com.__found.smart_library.global.exception.ErrorCode;
import java.math.BigDecimal;
import java.util.Collection;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 기준 변경의 예상 영향(미리보기). 아무것도 저장하지 않는다.
 *
 * <p>대상 회차의 Backend 종합 평가 도서마다, 저장된 평가축 점수(Backend 축은 종합 평가의 축별 결과, 희소성·내용 유효성은
 * 같은 회차의 JEV 결과)를 모아 {@link CompositeScoreCalculator} 로 현재 기준과 요청 기준을 각각 계산한다. 평가 지표를
 * 다시 계산하거나 JEV 를 호출하지 않으므로, 결과는 "그 회차를 새 기준으로 다시 종합 평가하면" 나올 판정과 같다.
 */
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class EvaluationPreviewService {

    private static final Set<CriterionType> JEV_AXES = Set.of(CriterionType.RARITY, CriterionType.CONTENT_VALIDITY);
    private static final String PREVIEW_VERSION = "preview";

    private final EvaluationSettingsService settingsService;
    private final BookEvaluationRepository evaluationRepository;
    private final CompositeEvaluationRunRepository runRepository;
    private final EvaluationCriterionResultRepository criterionResultRepository;
    private final ScanSessionRepository scanSessionRepository;
    private final CompositeScoreCalculator calculator;

    public EvaluationPreviewResponse preview(EvaluationPreviewRequest request) {
        Map<CriterionType, BigDecimal> requestedWeights = settingsService.validateWeights(request.weights());

        Long sessionId = request.sessionId() != null ? request.sessionId()
                : runRepository.findLatestSessionId().orElse(null);
        if (sessionId == null) {
            return new EvaluationPreviewResponse(null, null, null, 0, Counts.EMPTY, Counts.EMPTY);
        }
        ScanSession session = scanSessionRepository.findById(sessionId)
                .orElseThrow(() -> new BusinessException(ErrorCode.SCAN_SESSION_NOT_FOUND));

        Collection<Map<CriterionType, AxisScore>> books = loadScores(sessionId);
        EvaluationSettingsResponse active = settingsService.getActive();
        Counts current = count(books, toMap(active.weights()), active.disposalThreshold());
        Counts preview = count(books, requestedWeights, request.disposalThreshold());
        return new EvaluationPreviewResponse(session.getId(), session.getSessionName(), session.getTargetArea(),
                books.size(), current, preview);
    }

    /** 회차의 Backend 종합 평가 도서별 평가축 점수. 점수가 없는 축은 넣지 않는다(계산기가 평가 불가로 판단한다). */
    private Collection<Map<CriterionType, AxisScore>> loadScores(Long sessionId) {
        List<BookEvaluation> composites = evaluationRepository.findByScanSessionIdAndEvaluationType(sessionId,
                EvaluationType.BACKEND);
        if (composites.isEmpty()) {
            return List.of();
        }
        Map<Long, Map<CriterionType, AxisScore>> byBook = new HashMap<>();
        composites.forEach(e -> byBook.put(e.getBookId(), new EnumMap<>(CriterionType.class)));
        Map<Long, Long> bookByEvaluation = composites.stream()
                .collect(Collectors.toMap(BookEvaluation::getId, BookEvaluation::getBookId));
        Map<Long, BookEvaluation> jevByEvaluation = evaluationRepository
                .findByScanSessionIdAndEvaluationTypeAndBookIdIn(sessionId, EvaluationType.JEV, byBook.keySet())
                .stream().collect(Collectors.toMap(BookEvaluation::getId, Function.identity()));
        jevByEvaluation.values().forEach(e -> bookByEvaluation.put(e.getId(), e.getBookId()));

        for (EvaluationCriterionResult row : criterionResultRepository.findByEvaluationIdIn(bookByEvaluation.keySet())) {
            boolean fromJev = jevByEvaluation.containsKey(row.getEvaluationId());
            // JEV 평가의 축은 JEV 축만, 종합 평가의 축은 Backend 축만 쓴다(종합 평가 실행 때와 같은 출처).
            if (!CriterionType.ACTIVE.contains(row.getCriterionType()) || row.getNormalizedScore() == null
                    || fromJev != JEV_AXES.contains(row.getCriterionType())) {
                continue;
            }
            byBook.get(bookByEvaluation.get(row.getEvaluationId()))
                    .put(row.getCriterionType(), new AxisScore(row.getNormalizedScore(), null));
        }
        return byBook.values();
    }

    private Counts count(Collection<Map<CriterionType, AxisScore>> books, Map<CriterionType, BigDecimal> weights,
                         BigDecimal threshold) {
        int disposal = 0;
        int keep = 0;
        int notEvaluable = 0;
        for (Map<CriterionType, AxisScore> scores : books) {
            switch (calculator.calculate(scores, weights, threshold, PREVIEW_VERSION).status()) {
                case DISPOSAL_REVIEW -> disposal++;
                case KEEP -> keep++;
                default -> notEvaluable++;
            }
        }
        return new Counts(disposal, keep, notEvaluable);
    }

    private static Map<CriterionType, BigDecimal> toMap(List<CriterionWeight> weights) {
        Map<CriterionType, BigDecimal> map = new EnumMap<>(CriterionType.class);
        weights.forEach(w -> map.put(w.criterion(), w.weight()));
        return map;
    }
}
