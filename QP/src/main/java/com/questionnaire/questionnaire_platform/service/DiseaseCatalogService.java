package com.questionnaire.questionnaire_platform.service;

import com.questionnaire.questionnaire_platform.dto.DiseaseCatalogCreateRequest;
import com.questionnaire.questionnaire_platform.dto.DiseaseCatalogResponse;
import com.questionnaire.questionnaire_platform.dto.DiseaseCatalogUpdateRequest;
import com.questionnaire.questionnaire_platform.entity.DiseaseCatalog;
import com.questionnaire.questionnaire_platform.exception.DuplicateResourceException;
import com.questionnaire.questionnaire_platform.exception.ResourceInUseException;
import com.questionnaire.questionnaire_platform.exception.ResourceNotFoundException;
import com.questionnaire.questionnaire_platform.repository.DiseaseCatalogRepository;
import com.questionnaire.questionnaire_platform.repository.DiseaseRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

// Admin-managed catalog of disease types (entity doc comment) - previously only ever
// found-or-created implicitly by DiseaseAnswerWriter from a patient's free-text name, with no
// direct REST surface to manage it (CRUD gap). Not scoped to a session - this catalog is global,
// same pattern as WorkflowController/TemplateController's admin-content endpoints.
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class DiseaseCatalogService {

    private final DiseaseCatalogRepository diseaseCatalogRepository;
    private final DiseaseRepository diseaseRepository;

    @Transactional
    public DiseaseCatalogResponse create(DiseaseCatalogCreateRequest request) {
        if (diseaseCatalogRepository.findByName(request.name()).isPresent()) {
            throw new DuplicateResourceException("A disease catalog entry named '" + request.name() + "' already exists");
        }
        DiseaseCatalog catalog = new DiseaseCatalog();
        catalog.setName(request.name());
        catalog.setAbbreviation(request.abbreviation());
        catalog.setDefaultColor(request.defaultColor());
        catalog.setPriority(request.priority());
        LocalDateTime now = LocalDateTime.now();
        catalog.setCreatedAt(now);
        catalog.setUpdatedAt(now);
        return DiseaseCatalogResponse.from(diseaseCatalogRepository.save(catalog));
    }

    public List<DiseaseCatalogResponse> getAll() {
        return diseaseCatalogRepository.findAll().stream()
                .map(DiseaseCatalogResponse::from)
                .toList();
    }

    public DiseaseCatalogResponse getById(UUID id) {
        return DiseaseCatalogResponse.from(findOrThrow(id));
    }

    @Transactional
    public DiseaseCatalogResponse update(UUID id, DiseaseCatalogUpdateRequest request) {
        DiseaseCatalog catalog = findOrThrow(id);
        diseaseCatalogRepository.findByName(request.name())
                .filter(existing -> !existing.getId().equals(id))
                .ifPresent(existing -> {
                    throw new DuplicateResourceException("A disease catalog entry named '" + request.name() + "' already exists");
                });
        catalog.setName(request.name());
        catalog.setAbbreviation(request.abbreviation());
        catalog.setDefaultColor(request.defaultColor());
        catalog.setPriority(request.priority());
        catalog.setUpdatedAt(LocalDateTime.now());
        return DiseaseCatalogResponse.from(catalog);
    }

    @Transactional
    public void delete(UUID id) {
        DiseaseCatalog catalog = findOrThrow(id);
        if (diseaseRepository.existsByDiseaseCatalogId(id)) {
            throw new ResourceInUseException(
                    "Disease catalog entry '" + catalog.getName() + "' is referenced by a recorded diagnosis and cannot be deleted");
        }
        diseaseCatalogRepository.delete(catalog);
    }

    private DiseaseCatalog findOrThrow(UUID id) {
        return diseaseCatalogRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Disease catalog entry " + id + " not found"));
    }
}
