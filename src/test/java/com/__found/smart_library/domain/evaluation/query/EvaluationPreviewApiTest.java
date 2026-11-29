package com.__found.smart_library.domain.evaluation.query;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

/**
 * 기준 변경 예상 영향(미리보기) API 테스트(롤백). 평가축 점수를 직접 넣고, 저장된 판정과 상관없이
 * 현재 기준과 요청 기준으로 각각 다시 계산하는지 확인한다.
 */
class EvaluationPreviewApiTest extends EvaluationQueryTestSupport {

    private static final String URL = "/api/evaluation/settings/preview";
    private static final List<String> AXES = List.of("DEMAND", "RARITY", "DUPLICATION", "CONTENT_VALIDITY",
            "PHYSICAL_CONDITION");

    private Long sessionId;

    @BeforeEach
    void setUp() {
        createUser();
        // 저장된 설정이 없으면 기본값(기준 50, 모두 0.2)이 현재 기준이다.
        jdbc.update("delete from evaluation_criterion_weight");
        jdbc.update("delete from evaluation_profile");
        sessionId = session();
        // A: (80+90+70+50+60)/5 = 70, B: (40+50+30+10+20)/5 = 30, C: JEV 축 점수 없음
        evaluated("A", new String[] {"80", "70", "60"}, new String[] {"90", "50"});
        evaluated("B", new String[] {"40", "30", "20"}, new String[] {"50", "10"});
        evaluated("C", new String[] {"60", "60", "60"}, null);
        // 저장된 판정은 계산에 쓰지 않는다: 일부러 다른 값을 넣었다.
        jdbc.update("update book_evaluation set candidate_status = 'KEEP' where scan_session_id = ?", sessionId);
    }

    @Test
    @DisplayName("같은 평가축 점수로 현재 기준과 요청 기준을 각각 계산하고 아무것도 저장하지 않는다")
    void preview_countsCurrentAndRequested() throws Exception {
        long profiles = jdbc.queryForObject("select count(*) from evaluation_profile", Long.class);
        preview(body("25", List.of("0.2", "0.2", "0.2", "0.2", "0.2"), sessionId), auth("ROLE_LIBRARIAN"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.sessionId").value(sessionId))
                .andExpect(jsonPath("$.data.zone").value(prefix + "-Z"))
                .andExpect(jsonPath("$.data.sessionName").value("평가 조회 테스트"))
                .andExpect(jsonPath("$.data.evaluatedBooks").value(3))
                .andExpect(jsonPath("$.data.current.disposalReview").value(1))
                .andExpect(jsonPath("$.data.current.keep").value(1))
                .andExpect(jsonPath("$.data.current.notEvaluable").value(1))
                .andExpect(jsonPath("$.data.preview.disposalReview").value(2))
                .andExpect(jsonPath("$.data.preview.keep").value(0))
                .andExpect(jsonPath("$.data.preview.notEvaluable").value(1));
        assertThat(jdbc.queryForObject("select count(*) from evaluation_profile", Long.class)).isEqualTo(profiles);
    }

    @Test
    @DisplayName("가중치가 0인 평가축은 점수가 없어도 계산하고, 기준 점수와 같으면 후보다")
    void preview_zeroWeightAxis_andBoundary() throws Exception {
        // A: 80*.5+70*.25+60*.25 = 72.5, B: 32.5, C: 60(기준과 같음)
        preview(body("60", List.of("0.5", "0", "0.25", "0", "0.25"), sessionId), auth("ROLE_STUDENT_WORKER"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.preview.disposalReview").value(2))
                .andExpect(jsonPath("$.data.preview.keep").value(1))
                .andExpect(jsonPath("$.data.preview.notEvaluable").value(0));
    }

    @Test
    @DisplayName("회차를 생략하면 종합 평가를 가장 최근에 실행한 회차로 계산한다(평가 행의 시각이 아니라 실행 이력 기준)")
    void preview_latestSession() throws Exception {
        Long older = session();
        evaluatedIn(older, "D", new String[] {"10", "10", "10"}, new String[] {"10", "10"});
        // 평가 행은 older 가 더 최근이어도, 실행 이력은 sessionId 가 더 최근이다(결과가 같아 행이 바뀌지 않은 재실행).
        jdbc.update("update book_evaluation set evaluated_at = timestamp '2999-01-01 00:00:00' "
                + "where scan_session_id = ?", older);
        run(older, "2998-01-01 00:00:00");
        run(sessionId, "2998-06-01 00:00:00");
        preview(body("50", List.of("0.2", "0.2", "0.2", "0.2", "0.2"), null), auth("ROLE_LIBRARIAN"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.sessionId").value(sessionId))
                .andExpect(jsonPath("$.data.evaluatedBooks").value(3));

        // 실행 시각이 같으면 나중에 기록한 실행이다.
        run(older, "2998-06-01 00:00:00");
        preview(body("50", List.of("0.2", "0.2", "0.2", "0.2", "0.2"), null), auth("ROLE_LIBRARIAN"))
                .andExpect(jsonPath("$.data.sessionId").value(older))
                .andExpect(jsonPath("$.data.evaluatedBooks").value(1));
    }

    @Test
    @DisplayName("가중치 오류는 400 EVAL_001, 없는 회차는 404, 미인증은 401이다")
    void preview_errors() throws Exception {
        preview(body("50", List.of("0.3", "0.2", "0.2", "0.2", "0.2"), sessionId), auth("ROLE_LIBRARIAN"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("EVAL_001"));
        preview(body("100.5", List.of("0.2", "0.2", "0.2", "0.2", "0.2"), sessionId), auth("ROLE_LIBRARIAN"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("COMMON_001"));
        preview(body("50", List.of("0.2", "0.2", "0.2", "0.2", "0.2"), Long.MAX_VALUE), auth("ROLE_LIBRARIAN"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("SCAN_001"));
        mockMvc.perform(post(URL).contentType(MediaType.APPLICATION_JSON)
                        .content(body("50", List.of("0.2", "0.2", "0.2", "0.2", "0.2"), sessionId)))
                .andExpect(status().isUnauthorized());
    }

    private void run(Long session, String executedAt) {
        jdbc.update("insert into composite_evaluation_run (scan_session_id, profile_version, total_books, "
                + "executed_by, executed_at) values (?, 'default', 0, ?, ?::timestamp)", session, userId, executedAt);
    }

    private void evaluated(String suffix, String[] backendScores, String[] jevScores) {
        evaluatedIn(sessionId, suffix, backendScores, jevScores);
    }

    /** backendScores: 수요성·중복성·물리적 상태, jevScores: 희소성·내용 유효성(null 이면 JEV 결과 없음) */
    private void evaluatedIn(Long session, String suffix, String[] backendScores, String[] jevScores) {
        Long bookId = book(suffix, null);
        Long evaluationId = backend(session, bookId, "0", "KEEP", "테스트");
        backendAxis(evaluationId, "DEMAND", backendScores[0], backendScores[0]);
        backendAxis(evaluationId, "DUPLICATION", backendScores[1], backendScores[1]);
        backendAxis(evaluationId, "PHYSICAL_CONDITION", backendScores[2], backendScores[2]);
        if (jevScores != null) {
            Long jevId = jevEvaluation(session, bookId);
            jevAxis(jevId, "RARITY", jevScores[0], 3);
            jevAxis(jevId, "CONTENT_VALIDITY", jevScores[1], 3);
        }
    }

    private String body(String threshold, List<String> weights, Long session) throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("disposalThreshold", new BigDecimal(threshold));
        body.put("weights", IntStream.range(0, AXES.size())
                .mapToObj(i -> Map.of("criterion", AXES.get(i), "weight", new BigDecimal(weights.get(i))))
                .toList());
        if (session != null) {
            body.put("sessionId", session);
        }
        return objectMapper.writeValueAsString(body);
    }

    private ResultActions preview(String body, RequestPostProcessor auth) throws Exception {
        return mockMvc.perform(post(URL).with(auth).contentType(MediaType.APPLICATION_JSON).content(body));
    }
}
