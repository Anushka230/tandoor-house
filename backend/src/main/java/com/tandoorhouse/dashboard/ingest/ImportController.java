package com.tandoorhouse.dashboard.ingest;

import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.util.List;
import java.util.Map;

/** Owner-only. One workbook per request; the file is streamed to disk and processed in the background. */
@RestController
@RequestMapping("/api/imports")
public class ImportController {
    private final ImportService imports;
    public ImportController(ImportService imports) { this.imports = imports; }

    @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<Map<String, Object>> upload(@RequestParam("file") MultipartFile file, Authentication auth) throws Exception {
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(imports.submit(file, auth.getName()));
    }

    @GetMapping public List<Map<String, Object>> list() { return imports.list(); }
    /** Per-sheet counts, rejected rows and the reconciliation report (source file totals vs database totals). */
    @GetMapping("/{id}") public Map<String, Object> one(@PathVariable long id) { return imports.detail(id); }
    @PostMapping("/{id}/retry") public Map<String, Object> retry(@PathVariable long id) { return imports.retry(id); }
}
