package com.questionnaire.questionnaire_platform.entity;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDateTime;
import java.util.UUID;

// Global, admin-managed catalog of disease types - every DISEASE row references one of these.
// Separate from the pedigree export's own per-document diseases[] (<=4 "featured" entries with a
// rendering quadrant, assigned at export time, not stored here).
@Entity
@Table(name = "disease_catalog")
@Getter
@Setter
@NoArgsConstructor
public class DiseaseCatalog {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(updatable = false, nullable = false)
    private UUID id;

    @Column(nullable = false, unique = true)
    private String name;

    private String abbreviation;

    @Column(name = "default_color")
    private String defaultColor;

    // Admin-settable rendering priority: lower number = higher priority. Nullable - entries
    // created on the fly from a patient's free-text disease name (DiseaseAnswerWriter) start
    // unprioritized and sort after every explicitly-prioritized entry. Drives which <=4 distinct
    // diseases referenced in a given pedigree make the document-level quadrant legend
    // (PedigreeExportService.buildDiseaseCatalog) when more than 4 are present.
    @Column(name = "priority")
    private Integer priority;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt;

    @Column(name = "updated_at", nullable = false)
    private LocalDateTime updatedAt;
}
