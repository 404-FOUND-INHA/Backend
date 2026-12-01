package com.__found.smart_library.domain.shelf.controller;

import com.__found.smart_library.domain.shelf.dto.FloorLayout;
import com.__found.smart_library.domain.shelf.service.FloorLayoutService;
import com.__found.smart_library.global.response.ApiResponse;
import jakarta.validation.Valid;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/shelf-floors")
@RequiredArgsConstructor
public class FloorLayoutController {
    private final FloorLayoutService service;

    @GetMapping
    public ApiResponse<List<FloorLayout>> list() {
        return ApiResponse.ok(service.list());
    }

    @GetMapping("/rooms")
    public ApiResponse<List<FloorLayout.Room>> rooms() {
        return ApiResponse.ok(service.rooms());
    }

    @GetMapping("/{id}/layout")
    public ApiResponse<FloorLayout.Snapshot> layout(@PathVariable long id) {
        return ApiResponse.ok(service.layout(id));
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasRole('LIBRARIAN')")
    public ApiResponse<FloorLayout> create(@Valid @RequestBody FloorLayout.Create request) {
        return ApiResponse.ok(service.create(request));
    }

    @PutMapping("/{id}")
    @PreAuthorize("hasRole('LIBRARIAN')")
    public ApiResponse<FloorLayout> update(@PathVariable long id, @Valid @RequestBody FloorLayout.Update request) {
        return ApiResponse.ok(service.update(id, request));
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @PreAuthorize("hasRole('LIBRARIAN')")
    public void delete(@PathVariable long id, @RequestParam long revision) {
        service.delete(id, revision);
    }

    @PatchMapping("/{id}/layout")
    @PreAuthorize("hasRole('LIBRARIAN')")
    public ApiResponse<FloorLayout> save(@PathVariable long id, @Valid @RequestBody FloorLayout.Save request) {
        return ApiResponse.ok(service.save(id, request));
    }
}
