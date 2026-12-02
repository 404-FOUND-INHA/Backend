package com.__found.smart_library.domain.observation.service;

import com.__found.smart_library.domain.book.repository.BookMatchInfo;
import java.math.BigInteger;
import java.text.Normalizer;
import java.util.Comparator;
import java.util.regex.Pattern;

/** 청구기호 원문과 복본기호를 분리한 서가 정렬 키. */
record ShelfOrderKey(String callNumber, BigInteger numericCopy, String otherCopy) {
    private static final Pattern INLINE_COPY = Pattern.compile("(?iU)\\s+c\\s*\\.\\s*([0-9]+)$");
    private static final Pattern COPY_NUMBER = Pattern.compile("(?iU)(?:c\\s*\\.\\s*)?([0-9]+)");
    private static final Pattern WHITESPACE = Pattern.compile("(?U)\\s+");

    // 같은 청구기호에서는 복본 미표기, 숫자 복본(c.2 < c.10), 기타 복본기호 순이다.
    private static final BigInteger UNMARKED_COPY = BigInteger.valueOf(-1);
    static final Comparator<ShelfOrderKey> ORDER = Comparator.comparing(ShelfOrderKey::callNumber)
            .thenComparing(ShelfOrderKey::numericCopy, Comparator.nullsLast(Comparator.naturalOrder()))
            .thenComparing(ShelfOrderKey::otherCopy);

    static ShelfOrderKey of(BookMatchInfo book) {
        String call = WHITESPACE.matcher(Normalizer.normalize(book.callNumberRaw(), Normalizer.Form.NFC))
                .replaceAll(" ").strip();
        String copy = book.copyNumber() == null ? "" : book.copyNumber().strip();
        // 기존 CSV에는 복본기호가 별도 컬럼 대신 청구기호 끝에 들어 있는 경우도 있다.
        var suffix = INLINE_COPY.matcher(call);
        if (suffix.find()) {
            if (copy.isEmpty()) copy = suffix.group(1);
            call = call.substring(0, suffix.start());
        }
        if (copy.isEmpty()) return new ShelfOrderKey(call, UNMARKED_COPY, "");
        var number = COPY_NUMBER.matcher(copy);
        if (number.matches()) return new ShelfOrderKey(call, new BigInteger(number.group(1)), "");
        return new ShelfOrderKey(call, null, copy);
    }

    boolean matchesCopyHint(String suffix) {
        if (suffix == null) return UNMARKED_COPY.equals(numericCopy);
        // 요청에서 복본 단서는 점과 숫자로 검증된다. .02와 .2는 같은 복본이다.
        return numericCopy != null && numericCopy.equals(new BigInteger(suffix.substring(1)));
    }
}
