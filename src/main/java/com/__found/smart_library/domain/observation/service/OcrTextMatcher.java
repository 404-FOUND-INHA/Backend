package com.__found.smart_library.domain.observation.service;

import com.__found.smart_library.domain.book.entity.LifecycleStatus;
import com.__found.smart_library.domain.book.repository.BookMatchInfo;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class OcrTextMatcher {
    private static final Pattern COPY = Pattern.compile("(?U)\\bc\\s*\\.\\s*([0-9]+)\\b", Pattern.CASE_INSENSITIVE);
    private final JdbcTemplate jdbc;
    private final String sql;

    public OcrTextMatcher(JdbcTemplate jdbc) throws IOException {
        this.jdbc = jdbc;
        this.sql = new ClassPathResource("sql/ocr-text-match.sql").getContentAsString(StandardCharsets.UTF_8);
    }

    private record Hit(BookMatchInfo book, BigDecimal score) {}

    public MatchResult match(String text, String partialCopyMark) {
        String normalized = normalize(text);
        String compact = normalized.replace(" ", "");
        if (compact.isEmpty()) return MatchResult.noMatch(List.of());
        StringBuilder ordered = new StringBuilder("%");
        compact.codePoints().forEach(cp -> ordered.append(escape(Character.toString(cp))).append('%'));
        String[] probes = probes(compact);
        List<Hit> hits = jdbc.query(sql, ps -> {
            ps.setString(1, compact);
            ps.setString(2, ordered.toString());
            ps.setArray(3, ps.getConnection().createArrayOf("text", probes));
        }, (r, i) -> new Hit(new BookMatchInfo(r.getLong("book_id"), r.getString("registration_no"),
                r.getString("title"), r.getString("call_number_raw"), r.getString("classification_no"),
                r.getString("book_symbol"), r.getString("copy_number"), r.getObject("expected_shelf_id", Long.class),
                LifecycleStatus.valueOf(r.getString("lifecycle_status"))),
                r.getBigDecimal("score")));
        if (hits.isEmpty()) return MatchResult.noMatch(List.of());
        if (hits.size() > 1) hits = resolveCopies(hits, normalized, partialCopyMark);
        // 남은 동점 후보 중 임의로 고른 도서는 주변 도서의 순서 판정까지 왜곡한다.
        if (hits.size() > 1) {
            List<MatchResult.Candidate> candidates = new ArrayList<>();
            for (Hit hit : hits.subList(0, Math.min(hits.size(), BookMatcher.MAX_CANDIDATES))) {
                // 원문 점수만으로는 어떤 청구기호 구성 요소가 일치했는지 알 수 없다.
                candidates.add(new MatchResult.Candidate(candidates.size() + 1, hit.book(), null));
            }
            return MatchResult.ambiguous(candidates);
        }
        Hit selected = hits.get(0);
        return new MatchResult(MatchResult.Outcome.MATCHED, selected.book(), selected.score(), List.of());
    }

    private static List<Hit> resolveCopies(List<Hit> hits, String text, String partialCopyMark) {
        BookMatchInfo first = hits.get(0).book();
        String call = ShelfOrderKey.of(first).callNumber();
        String title = normalize(first.title());
        if (!hits.stream().allMatch(hit -> normalize(hit.book().title()).equals(title)
                && ShelfOrderKey.of(hit.book()).callNumber().equals(call))) return hits;

        var fullCopy = COPY.matcher(text);
        String hint = partialCopyMark;
        if (fullCopy.find()) {
            hint = "." + fullCopy.group(1);
            if (fullCopy.find()) return hits;
        }
        List<Hit> preferred = new ArrayList<>();
        for (Hit hit : hits) {
            if (ShelfOrderKey.of(hit.book()).matchesCopyHint(hint)) preferred.add(hit);
        }
        return preferred.isEmpty() ? hits : preferred;
    }

    private static String normalize(String text) {
        return Normalizer.normalize(text, Normalizer.Form.NFC).replaceAll("(?U)\\s+", " ").trim().toLowerCase(Locale.ROOT);
    }

    private static String escape(String s) {
        return s.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
    }

    private static String[] probes(String compact) {
        int[] units = Normalizer.normalize(compact, Normalizer.Form.NFD).codePoints().toArray();
        int width = Math.min(3, units.length);
        List<String> grams = new ArrayList<>();
        List<String> patterns = new ArrayList<>();
        for (int i = 0; i <= units.length - width; i++) {
            String gram = escape(new String(units, i, width));
            grams.add(gram);
            patterns.add("%" + gram + "%");
        }
        int stride = Math.max(width, grams.size() / 2);
        for (int i = 0; i + stride < grams.size(); i++) {
            patterns.add("%" + grams.get(i) + "%" + grams.get(i + stride) + "%");
        }
        return patterns.toArray(String[]::new);
    }
}
