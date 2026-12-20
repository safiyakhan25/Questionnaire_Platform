package com.questionnaire.questionnaire_platform.web;

import com.questionnaire.questionnaire_platform.entity.Disease;
import com.questionnaire.questionnaire_platform.entity.DiseaseCatalog;
import com.questionnaire.questionnaire_platform.entity.DiseaseCodeSystemType;
import com.questionnaire.questionnaire_platform.entity.DiseaseStatusType;
import com.questionnaire.questionnaire_platform.entity.Person;
import com.questionnaire.questionnaire_platform.repository.DiseaseCatalogRepository;
import com.questionnaire.questionnaire_platform.repository.DiseaseRepository;
import com.questionnaire.questionnaire_platform.repository.PersonRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.UUID;

import static org.hamcrest.Matchers.is;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

// CRUD gap closed: DISEASE_CATALOG was previously only ever found-or-created implicitly by
// DiseaseAnswerWriter from a patient's free-text name, with no REST surface for an admin to curate
// it directly (set abbreviation/color/priority, or remove an unused entry).
@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class DiseaseCatalogControllerTest {

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private DiseaseCatalogRepository diseaseCatalogRepository;
    @Autowired
    private DiseaseRepository diseaseRepository;
    @Autowired
    private PersonRepository personRepository;

    @Test
    void createsAndFetchesADiseaseCatalogEntry() throws Exception {
        mockMvc.perform(post("/api/v1/admin/disease-catalog")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Breast Cancer\",\"abbreviation\":\"BC\",\"defaultColor\":\"#ff0000\",\"priority\":1}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.name", is("Breast Cancer")))
                .andExpect(jsonPath("$.priority", is(1)));

        mockMvc.perform(get("/api/v1/admin/disease-catalog"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].name", is("Breast Cancer")));
    }

    @Test
    void rejectsADuplicateNameOnCreate() throws Exception {
        seedCatalog("Diabetes", null);

        mockMvc.perform(post("/api/v1/admin/disease-catalog")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Diabetes\"}"))
                .andExpect(status().isConflict());
    }

    @Test
    void updatesAnExistingEntrysPriority() throws Exception {
        UUID id = seedCatalog("Colorectal Cancer", null);

        mockMvc.perform(put("/api/v1/admin/disease-catalog/" + id)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Colorectal Cancer\",\"priority\":2}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.priority", is(2)));
    }

    @Test
    void deletingAnUnreferencedEntrySucceeds() throws Exception {
        UUID id = seedCatalog("Unused Disease", null);

        mockMvc.perform(delete("/api/v1/admin/disease-catalog/" + id))
                .andExpect(status().isNoContent());
        mockMvc.perform(get("/api/v1/admin/disease-catalog/" + id))
                .andExpect(status().isNotFound());
    }

    @Test
    void deletingAnEntryReferencedByARecordedDiagnosisIsRejected() throws Exception {
        UUID id = seedCatalog("Referenced Disease", null);
        LocalDateTime now = LocalDateTime.now();
        Person person = new Person();
        person.setIsActive(true);
        person.setCreatedAt(now);
        person.setUpdatedAt(now);
        person = personRepository.save(person);

        Disease disease = new Disease();
        disease.setPerson(person);
        disease.setDiseaseCatalog(diseaseCatalogRepository.findById(id).orElseThrow());
        disease.setCodeSystem(DiseaseCodeSystemType.CUSTOM);
        disease.setCodeId("Referenced Disease");
        disease.setStatus(DiseaseStatusType.REPORTED);
        diseaseRepository.save(disease);

        mockMvc.perform(delete("/api/v1/admin/disease-catalog/" + id))
                .andExpect(status().isConflict());
    }

    private UUID seedCatalog(String name, Integer priority) {
        LocalDateTime now = LocalDateTime.now();
        DiseaseCatalog catalog = new DiseaseCatalog();
        catalog.setName(name);
        catalog.setPriority(priority);
        catalog.setCreatedAt(now);
        catalog.setUpdatedAt(now);
        return diseaseCatalogRepository.save(catalog).getId();
    }
}
