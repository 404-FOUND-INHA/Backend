package com.__found.smart_library.domain.observation.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.test.web.servlet.MvcResult;

class VisionObservationParserAbsentApiTest extends VisionReceiveTestSupport {

    @Test
    @DisplayName("파서 구현이 없으면 신규 수신은 503(SCAN_004)이고 저장·상태 변경이 없다")
    void receive_parserAbsent_returns503AndSavesNothing() throws Exception {
        Fixture fx = fixture(3);
        Scenario scenario = standardScenario(fx);
        Map<String, Object> before = snapshot(fx.sessionId());

        MvcResult result = send(scenario.body());

        assertThat(status(result)).isEqualTo(503);
        assertThat(json(result).get("code").asString()).isEqualTo("SCAN_004");
        assertThat(snapshot(fx.sessionId())).isEqualTo(before);
        assertThat(sessionStatus(fx.sessionId())).isEqualTo("IN_PROGRESS");
    }

    @Test
    @DisplayName("관측이 0권인 요청도 파서 구현이 없으면 503 이다 (성공한 것처럼 REVIEW 로 넘어가지 않는다)")
    void receive_parserAbsentWithEmptyShelves_returns503() throws Exception {
        Fixture fx = fixture(2);

        MvcResult result = send(emptyBody(fx));

        assertThat(status(result)).isEqualTo(503);
        assertThat(sessionStatus(fx.sessionId())).isEqualTo("IN_PROGRESS");
    }

    @Test
    @DisplayName("이미 수신한 결과의 동일 재전송은 파서 구현이 없어도 200 이다")
    void resend_parserAbsent_returns200() throws Exception {
        Fixture fx = fixture(2);
        // 수신이 끝난 상태(REVIEW, 모든 서가 수신 완료, 0권)를 직접 만든다.
        jdbc.update("update scan_session set status = 'REVIEW' where scan_session_id = ?", fx.sessionId());
        jdbc.update("update scan_session_shelf set scan_status = 'RESULT_RECEIVED', detected_book_count = 0 "
                + "where scan_session_id = ?", fx.sessionId());
        Map<String, Object> before = snapshot(fx.sessionId());

        MvcResult result = send(emptyBody(fx));

        assertThat(status(result)).isEqualTo(200);
        assertThat(json(result).get("data").get("status").asString()).isEqualTo("REVIEW");
        assertThat(snapshot(fx.sessionId())).isEqualTo(before);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void rawTextResolvesPartialCopyAndChecksReplayEvidence(boolean inlineCopy) throws Exception {
        Fixture fx = fixture(1);
        Long shelfId = fx.shelfIds().get(0);
        Long original = book("K", null, shelfId, "NORMAL");
        Long copy = book("K", inlineCopy ? null : "c.2", shelfId, "NORMAL");
        if (inlineCopy) {
            jdbc.update("update book set call_number_raw = call_number_raw || ' c.2' where book_id = ?", copy);
        }
        String text = cls("K") + " " + sym("K");
        var partial = new HashMap<String, Object>(Map.of("detectedOrder", 2, "ocrText", text, "partialCopyMark", ".2"));
        var request = body(fx.sessionId(), shelf(fx.shelfCodes().get(0),
                Map.of("detectedOrder", 1, "ocrText", text), partial, Map.of("detectedOrder", 3, "ocrText", "")));

        assertThat(status(send(request))).isEqualTo(201);
        var rows = observations(fx.sessionId());
        assertThat(rows.get(0).get("book_id")).isEqualTo(original);
        assertThat(rows.get(1).get("book_id")).isEqualTo(copy);
        assertThat(rows.get(2).get("book_id")).isNull();
        assertThat(status(send(request))).isEqualTo(200);
        partial.remove("partialCopyMark");
        assertThat(status(send(request))).isEqualTo(409);
        partial.put("partialCopyMark", ".2");
        partial.put("ocrText", text + " altered");
        assertThat(status(send(request))).isEqualTo(409);
        assertThat(observations(fx.sessionId())).isEqualTo(rows);
    }

    @Test
    void zeroScoreRequiresReviewEvenWithPartialCopyMark() throws Exception {
        Fixture fx = fixture(1);
        Long shelfId = fx.shelfIds().get(0);
        book("Z", null, shelfId, "NORMAL");
        book("Z", "c.2", shelfId, "NORMAL");
        var request = body(fx.sessionId(), shelf(fx.shelfCodes().get(0),
                Map.of("detectedOrder", 1, "ocrText", "☃☃☃", "partialCopyMark", ".2")));

        assertThat(status(send(request))).isEqualTo(201);
        assertThat(observations(fx.sessionId())).singleElement().satisfies(row -> {
            assertThat(row.get("book_id")).isNull();
            assertThat(row.get("analysis_status")).isEqualTo("REVIEW_REQUIRED");
            assertThat(row.get("status_reason")).isEqualTo("NO_MATCH");
        });
    }

    @Test
    void fullCopyNumberDistinguishesAnOtherwiseMatchingPrefix() throws Exception {
        Fixture fx = fixture(1);
        Long shelfId = fx.shelfIds().get(0);
        book("P", "c.20", shelfId, "NORMAL");
        Long copyTwo = book("P", "c.2", shelfId, "NORMAL");
        String text = cls("P") + " " + sym("P") + " c.2";
        var request = body(fx.sessionId(), shelf(fx.shelfCodes().get(0), Map.of("detectedOrder", 1, "ocrText", text)));
        assertThat(status(send(request))).isEqualTo(201);
        assertThat(observations(fx.sessionId()).get(0).get("book_id")).isEqualTo(copyTwo);
    }

    @Test
    void rawTextKeepsUnresolvedTiesForReview() throws Exception {
        Fixture fx = fixture(1);
        Long first = book("T", "c.2", fx.shelfIds().get(0), "NORMAL");
        Long second = book("T", "c.3", fx.shelfIds().get(0), "NORMAL");
        var request = body(fx.sessionId(), shelf(fx.shelfCodes().get(0),
                Map.of("detectedOrder", 1, "ocrText", cls("T") + sym("T"))));
        assertThat(status(send(request))).isEqualTo(201);
        var row = observations(fx.sessionId()).get(0);
        assertThat(row.get("book_id")).isNull();
        assertThat(row.get("analysis_status")).isEqualTo("REVIEW_REQUIRED");
        assertThat(row.get("status_reason")).isEqualTo("AMBIGUOUS_MATCH");
        var candidates = jdbc.queryForList("select book_id, match_reason from observation_match_candidate "
                + "where observation_id = ? order by candidate_rank", row.get("observation_id"));
        assertThat(candidates).extracting(c -> c.get("book_id")).containsExactly(first, second);
        assertThat(candidates).extracting(c -> c.get("match_reason")).containsOnlyNulls();
    }

    @Test
    void orderCheckUsesDetectedOrderPerShelfAndSurvivesReplay() throws Exception {
        Fixture fx = fixture(2);
        Long firstShelf = fx.shelfIds().get(0);
        Long secondShelf = fx.shelfIds().get(1);
        for (String key : new String[]{"A", "B", "C", "D", "E", "F"}) {
            book(key, null, firstShelf, "NORMAL");
        }
        book("X", null, secondShelf, "NORMAL");
        book("0", null, secondShelf, "NORMAL");
        // 첫 서가에서 E는 누락, D는 B와 C 앞에 있고, X는 다른 서가 소속이다.
        var request = body(fx.sessionId(), shelf(fx.shelfCodes().get(0),
                spine(9, "F"), spine(4, "D"), spine(1, "A"), spine(5, "X"),
                spine(7, "B"), spine(8, "C"), Map.of("detectedOrder", 3, "ocrText", "")),
                shelf(fx.shelfCodes().get(1), spine(1, "0")));

        var received = send(request);
        assertThat(status(received)).isEqualTo(201);
        var counts = json(received).get("data");
        assertThat(counts.get("normalCount").asInt()).isEqualTo(5);
        assertThat(counts.get("misplacedCount").asInt()).isEqualTo(2);
        assertThat(counts.get("reviewRequiredCount").asInt()).isEqualTo(1);

        var detail = mockMvc.perform(get("/api/scan-sessions/{session}/shelves/{shelf}/observations",
                fx.sessionId(), firstShelf).with(jwt())).andReturn();
        assertThat(status(detail)).isEqualTo(200);
        var items = json(detail).get("data").get("observations");
        assertThat(items.size()).isEqualTo(7);
        assertThat(items.get(1).get("statusReason").asString()).isEqualTo("OCR_FAILED");
        assertThat(items.get(2).get("detectedOrder").asInt()).isEqualTo(4);
        assertThat(items.get(2).get("analysisStatus").asString()).isEqualTo("MISPLACED");
        assertThat(items.get(2).get("statusReason").asString()).isEqualTo("SHELF_ORDER_ERROR");
        assertThat(items.get(2).get("matchConfidence").asDouble()).isEqualTo(1.0);
        assertThat(items.get(3).get("statusReason").asString()).isEqualTo("WRONG_SHELF");
        var beforeReplay = snapshot(fx.sessionId());
        assertThat(status(send(request))).isEqualTo(200);
        assertThat(snapshot(fx.sessionId())).isEqualTo(beforeReplay);
    }

    private Map<String, Object> spine(int order, String key) {
        return Map.of("detectedOrder", order, "ocrText", cls(key) + " " + sym(key));
    }
}
