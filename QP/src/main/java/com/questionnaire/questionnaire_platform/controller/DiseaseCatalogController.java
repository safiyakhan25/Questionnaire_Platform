package com.questionnaire.questionnaire_platform.controller;

import com.questionnaire.questionnaire_platform.dto.DiseaseCatalogCreateRequest;
import com.questionnaire.questionnaire_platform.dto.DiseaseCatalogResponse;
import com.questionnaire.questionnaire_platform.dto.DiseaseCatalogUpdateRequest;
import com.questionnaire.questionnaire_platform.service.DiseaseCatalogService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/admin")
@RequiredArgsConstructor
public class DiseaseCatalogController {

    private final DiseaseCatalogService diseaseCatalogService;

    @PostMapping("/disease-catalog")
    public ResponseEntity<DiseaseCatalogResponse> create(@Valid @RequestBody DiseaseCatalogCreateRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED).body(diseaseCatalogService.create(request));
    }

    @GetMapping("/disease-catalog")
    public ResponseEntity<List<DiseaseCatalogResponse>> getAll() {
        return ResponseEntity.ok(diseaseCatalogService.getAll());
    }

    @GetMapping("/disease-catalog/{id}")
    public ResponseEntity<DiseaseCatalogResponse> getById(@PathVariable UUID id) {
        return ResponseEntity.ok(diseaseCatalogService.getById(id));
    }

    @PutMapping("/disease-catalog/{id}")
    public ResponseEntity<DiseaseCatalogResponse> update(@PathVariable UUID id,
                                                            @Valid @RequestBody DiseaseCatalogUpdateRequest request) {
        return ResponseEntity.ok(diseaseCatalogService.update(id, request));
    }

    @DeleteMapping("/disease-catalog/{id}")
    public ResponseEntity<Void> delete(@PathVariable UUID id) {
        diseaseCatalogService.delete(id);
        return ResponseEntity.noContent().build();
    }
}
