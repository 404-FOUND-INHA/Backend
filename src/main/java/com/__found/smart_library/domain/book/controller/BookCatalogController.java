package com.__found.smart_library.domain.book.controller;

import com.__found.smart_library.domain.book.dto.BookCatalog;
import com.__found.smart_library.domain.book.repository.BookCatalogRepository;
import com.__found.smart_library.global.response.ApiResponse;
import com.__found.smart_library.global.response.PageResponse;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequiredArgsConstructor
@RequestMapping("/api/books")
public class BookCatalogController {
    private final BookCatalogRepository catalog;

    @GetMapping("/statistics")
    public ApiResponse<BookCatalog.Statistics> statistics() {
        return ApiResponse.ok(catalog.statistics());
    }

    @GetMapping("/catalog")
    public ApiResponse<BookCatalog> list(
            @Valid @ModelAttribute BookCatalog.Filter filter,
            @RequestParam(defaultValue = "ALL") BookCatalog.View view,
            @RequestParam(defaultValue = "RECENT") BookCatalog.Sort sort,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {
        return ApiResponse.ok(catalog.list(filter, view, sort, page, size));
    }

    @GetMapping("/{bookId}/inspections")
    public ApiResponse<PageResponse<BookCatalog.Inspection>> inspections(
            @PathVariable Long bookId, @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "10") int size) {
        return ApiResponse.ok(catalog.inspections(bookId, page, size));
    }
}
