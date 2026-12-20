package com.questionnaire.questionnaire_platform.service;

import com.questionnaire.questionnaire_platform.dto.AnswerSubmitRequest;
import com.questionnaire.questionnaire_platform.dto.AssessmentStartRequest;
import com.questionnaire.questionnaire_platform.dto.CurrentTemplateResponse;
import com.questionnaire.questionnaire_platform.entity.Person;
import com.questionnaire.questionnaire_platform.entity.QuestionType;
import com.questionnaire.questionnaire_platform.entity.SubjectScope;
import com.questionnaire.questionnaire_platform.repository.PersonRepository;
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
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static com.questionnaire.questionnaire_platform.support.TestFixtures.createQuestion;
import static com.questionnaire.questionnaire_platform.support.TestFixtures.createTemplate;
import static com.questionnaire.questionnaire_platform.support.TestFixtures.createWorkflow;
import static org.assertj.core.api.Assertions.assertThat;

// Regression test for the lost-update race: before PersonRepository.findByIdForUpdate /
// FamilyMemberRepository.findByIdForUpdate existed, two answers submitted for the same subject
// close enough together would each load a stale Person snapshot, and whichever transaction
// committed last would silently revert the other's field to null (reproduced for real this
// session: a live session's first_name/last_name ended up NULL despite both being correctly
// recorded in question_response).
//
// Deliberately NOT @Transactional at the class level - this test needs genuinely separate
// connections/transactions racing each other, not one outer transaction every service call joins.
// Each thread therefore commits for real, so cleanup happens by hand in @AfterEach rather than
// via test-transaction rollback.
@SpringBootTest
class SubmitAnswerConcurrencyTest {

    @Autowired
    private WorkflowService workflowService;
    @Autowired
    private TemplateService templateService;
    @Autowired
    private QuestionService questionService;
    @Autowired
    private AssessmentService assessmentService;
    @Autowired
    private PersonRepository personRepository;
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
    private List<UUID> questionIds;
    private static final List<String> ANSWER_KEYS =
            List.of("first_name", "last_name", "middle_name", "preferred_name", "primary_contact");

    @BeforeEach
    void seedSessionWithFiveIndependentTextQuestions() throws Exception {
        // A random, collision-proof displayOrder - workflow.display_order is uniquely constrained
        // across ALL workflows (not scoped to code), so a fixed value would collide with any prior
        // run's leftovers.
        int displayOrder = 1000 + Math.abs(UUID.randomUUID().hashCode() % 100000);
        workflowId = createWorkflow(workflowService, "CONCURRENCY_WF_" + UUID.randomUUID(), displayOrder);
        templateId = createTemplate(templateService, workflowId, "BASIC", 1, null, SubjectScope.PROBAND_ONLY);

        questionIds = new java.util.ArrayList<>();
        int order = 1;
        for (String answerKey : ANSWER_KEYS) {
            questionIds.add(createQuestion(questionService, templateId, answerKey, QuestionType.TEXT, order++,
                    null, objectMapper.readTree("{\"required\":false}"), null));
        }

        CurrentTemplateResponse started = assessmentService.start(new AssessmentStartRequest(null));
        sessionId = started.sessionId();
        personId = sessionRepository.findById(sessionId).orElseThrow().getPerson().getId();
    }

    @AfterEach
    void cleanUp() {
        // Raw JDBC, not JPA - this test's writes happened on separate threads/connections/persistence
        // contexts than this one, so there's nothing for an EntityManager here to usefully cascade.
        jdbcTemplate.update("DELETE FROM question_response WHERE session_id = ?", sessionId);
        jdbcTemplate.update("DELETE FROM questionnaire_session WHERE session_id = ?", sessionId);
        jdbcTemplate.update("DELETE FROM person WHERE id = ?", personId);
        jdbcTemplate.update("DELETE FROM question WHERE template_id = ?", templateId);
        jdbcTemplate.update("DELETE FROM template WHERE id = ?", templateId);
        jdbcTemplate.update("DELETE FROM workflow WHERE id = ?", workflowId);
    }

    @Test
    void fiveConcurrentAnswersForTheSameProbandAllPersistWithoutLosingEachOther() throws Exception {
        int threadCount = ANSWER_KEYS.size();
        ExecutorService pool = Executors.newFixedThreadPool(threadCount);
        CountDownLatch ready = new CountDownLatch(threadCount);
        CountDownLatch go = new CountDownLatch(1);

        List<Future<Void>> futures = new ArrayList<>();
        try {
            for (int i = 0; i < threadCount; i++) {
                UUID questionId = questionIds.get(i);
                String value = "value-" + ANSWER_KEYS.get(i);
                Callable<Void> task = () -> {
                    ready.countDown();
                    go.await(5, TimeUnit.SECONDS);
                    assessmentService.submitAnswer(sessionId,
                            new AnswerSubmitRequest(questionId, objectMapper.readTree("\"" + value + "\""), null));
                    return null;
                };
                futures.add(pool.submit(task));
            }

            assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            // Release every thread as close to simultaneously as possible - this is what actually
            // exercises the race the pessimistic lock closes off.
            go.countDown();

            // .get() on every future - a swallowed exception on any one thread (e.g. a lock-wait
            // timeout) would otherwise look identical to "that field silently lost its value".
            for (Future<Void> future : futures) {
                future.get(10, TimeUnit.SECONDS);
            }
        } finally {
            pool.shutdownNow();
        }

        Person person = personRepository.findById(personId).orElseThrow();
        assertThat(person.getFirstName()).isEqualTo("value-first_name");
        assertThat(person.getLastName()).isEqualTo("value-last_name");
        assertThat(person.getMiddleName()).isEqualTo("value-middle_name");
        assertThat(person.getPreferredName()).isEqualTo("value-preferred_name");
        assertThat(person.getPrimaryContact()).isEqualTo("value-primary_contact");
    }
}
