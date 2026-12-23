package com.sentrilend.controller;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.http.ResponseEntity;

import java.util.List;

/** Lists are sent a page at a time, so one request can never load a whole table. */
final class Paging {

    private static final int MAX_SIZE = 200;

    private Paging() {}

    /** Sorted by id, so no row is skipped or repeated between two pages. */
    static Pageable byId(int page, int size) {
        return PageRequest.of(Math.max(page, 0), Math.clamp(size, 1, MAX_SIZE), Sort.by("id"));
    }

    static <T> ResponseEntity<List<T>> response(Page<T> page) {
        return ResponseEntity.ok()
                .header("X-Total-Count", String.valueOf(page.getTotalElements()))
                .body(page.getContent());
    }
}
