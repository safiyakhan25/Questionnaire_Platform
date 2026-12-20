package com.questionnaire.questionnaire_platform.service;

import com.questionnaire.questionnaire_platform.dto.AssessmentStartRequest;
import com.questionnaire.questionnaire_platform.dto.FamilyMemberCreateRequest;
import com.questionnaire.questionnaire_platform.entity.MaternalPaternalSideType;
import com.questionnaire.questionnaire_platform.entity.PartnerRelationship;
import com.questionnaire.questionnaire_platform.entity.QuestionType;
import com.questionnaire.questionnaire_platform.entity.RelationshipType;
import com.questionnaire.questionnaire_platform.entity.SubjectScope;
import com.questionnaire.questionnaire_platform.exception.DuplicateResourceException;
import com.questionnaire.questionnaire_platform.repository.FamilyMemberRoleRepository;
import com.questionnaire.questionnaire_platform.repository.PartnerRelationshipRepository;
import com.questionnaire.questionnaire_platform.repository.QuestionnaireSessionRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.ObjectMapper;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static com.questionnaire.questionnaire_platform.support.TestFixtures.createQuestion;
import static com.questionnaire.questionnaire_platform.support.TestFixtures.createTemplate;
import static com.questionnaire.questionnaire_platform.support.TestFixtures.createWorkflow;
import static org.assertj.core.api.Assertions.assertThat;

// Regression test for the second concurrency race found in the final audit pass: scopeHasRole()
// and autoLinkOppositeParentAsPartner() in FamilyMemberService.create() are both check-then-act
// against the scope's existing roles/relationships - without a lock, two concurrent "add family
// member" calls for the same scope could each pass their own check before either commits,
// producing a duplicate role or partner-relationship row. Deliberately NOT @Transactional at the
// class level, same reasoning as SubmitAnswerConcurrencyTest - this needs genuinely separate
// transactions racing each other, not one outer transaction every service call joins.
@SpringBootTest
class FamilyMemberRoleConcurrencyTest {

    @Autowired
    private WorkflowService workflowService;
    @Autowired
    private TemplateService templateService;
    @Autowired
    private QuestionService questionService;
    @Autowired
    private AssessmentService assessmentService;
    @Autowired
    private FamilyMemberService familyMemberService;
    @Autowired
    private FamilyMemberRoleRepository familyMemberRoleRepository;
    @Autowired
    private PartnerRelationshipRepository partnerRelationshipRepository;
    @Autowired
    private QuestionnaireSessionRepository sessionRepository;
    @Autowired
    private ObjectMapper objectMapper;
    @Autowired
    private JdbcTemplate jdbcTemplate;

    private UUID workflowId;
    private UUID templateId;
    private UUID sessionId;
    private UUID personId;
    private final List<UUID> createdFamilyMemberIds = new ArrayList<>();

    @BeforeEach
    void seedSession() throws Exception {
        int displayOrder = 1000 + Math.abs(UUID.randomUUID().hashCode() % 100000);
        workflowId = createWorkflow(workflowService, "FM_ROLE_CONCURRENCY_WF_" + UUID.randomUUID(), displayOrder);
        templateId = createTemplate(templateService, workflowId, "BASIC", 1, null, SubjectScope.PROBAND_ONLY);
        createQuestion(questionService, templateId, "first_name", QuestionType.TEXT, 1,
                null, objectMapper.readTree("{\"required\":false}"), null);

        sessionId = assessmentService.start(new AssessmentStartRequest(null)).sessionId();
        personId = sessionRepository.findById(sessionId).orElseThrow().getPerson().getId();
        createdFamilyMemberIds.clear();
    }

    @AfterEach
    void cleanUp() {
        jdbcTemplate.update("DELETE FROM partner_relationship WHERE proband_id = ?", personId);
        jdbcTemplate.update("DELETE FROM family_member_role WHERE scope_person_id = ?", personId);
        for (UUID familyMemberId : createdFamilyMemberIds) {
            jdbcTemplate.update("DELETE FROM family_member_role WHERE family_member_id = ?", familyMemberId);
        }
        for (UUID familyMemberId : createdFamilyMemberIds) {
            jdbcTemplate.update("DELETE FROM family_member WHERE id = ?", familyMemberId);
        }
        jdbcTemplate.update("DELETE FROM questionnaire_session WHERE session_id = ?", sessionId);
        jdbcTemplate.update("DELETE FROM person WHERE id = ?", personId);
        jdbcTemplate.update("DELETE FROM question WHERE template_id = ?", templateId);
        jdbcTemplate.update("DELETE FROM template WHERE id = ?", templateId);
        jdbcTemplate.update("DELETE FROM workflow WHERE id = ?", workflowId);
    }

    @Test
    void twoConcurrentAttemptsToAddTheSameSingularRoleUnderOneScopeOnlyPersistOne() throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch go = new CountDownLatch(1);
        Callable<UUID> task = () -> {
            ready.countDown();
            go.await(5, TimeUnit.SECONDS);
            return familyMemberService.create(sessionId,
                    new FamilyMemberCreateRequest(RelationshipType.MOTHER, MaternalPaternalSideType.MATERNAL)).id();
        };

        List<Future<UUID>> futures = new ArrayList<>();
        int succeeded = 0;
        int duplicateRejected = 0;
        try {
            futures.add(pool.submit(task));
            futures.add(pool.submit(task));
            assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            go.countDown();

            for (Future<UUID> future : futures) {
                try {
                    createdFamilyMemberIds.add(future.get(10, TimeUnit.SECONDS));
                    succeeded++;
                } catch (ExecutionException e) {
                    assertThat(e.getCause()).isInstanceOf(DuplicateResourceException.class);
                    duplicateRejected++;
                }
            }
        } finally {
            pool.shutdownNow();
        }

        assertThat(succeeded).isEqualTo(1);
        assertThat(duplicateRejected).isEqualTo(1);
        assertThat(familyMemberRoleRepository.findAllByScopePersonIdAndRelationshipType(personId, RelationshipType.MOTHER))
                .hasSize(1);
    }

    @Test
    void concurrentlyAddingMotherAndFatherUnderOneScopeCreatesExactlyOnePartnerRelationship() throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch go = new CountDownLatch(1);
        Callable<UUID> motherTask = () -> {
            ready.countDown();
            go.await(5, TimeUnit.SECONDS);
            return familyMemberService.create(sessionId,
                    new FamilyMemberCreateRequest(RelationshipType.MOTHER, MaternalPaternalSideType.MATERNAL)).id();
        };
        Callable<UUID> fatherTask = () -> {
            ready.countDown();
            go.await(5, TimeUnit.SECONDS);
            return familyMemberService.create(sessionId,
                    new FamilyMemberCreateRequest(RelationshipType.FATHER, MaternalPaternalSideType.PATERNAL)).id();
        };

        Future<UUID> motherFuture = pool.submit(motherTask);
        Future<UUID> fatherFuture = pool.submit(fatherTask);
        try {
            assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            go.countDown();
            createdFamilyMemberIds.add(motherFuture.get(10, TimeUnit.SECONDS));
            createdFamilyMemberIds.add(fatherFuture.get(10, TimeUnit.SECONDS));
        } finally {
            pool.shutdownNow();
        }

        List<PartnerRelationship> links = partnerRelationshipRepository.findAllByProbandIdOrderByCreatedAtAsc(personId);
        assertThat(links).hasSize(1);
    }
}
