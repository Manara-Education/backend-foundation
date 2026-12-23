package com.manara.backend.course.integration;

import com.manara.backend.course.dto.CourseDetailsResponse;
import com.manara.backend.course.dto.InstructorCourseResponse;
import com.manara.backend.course.dto.LearnerModuleResponse;
import com.manara.backend.course.model.CourseStatus;
import com.manara.backend.lesson.dto.LessonResponse;
import com.manara.backend.lesson.model.CompletedLesson;
import com.manara.backend.lesson.service.LessonService;
import com.manara.backend.profile.model.Student;
import com.manara.backend.user.model.User;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.util.List;

import static com.manara.backend.course.integration.CourseAuthoringFixtures.lesson;
import static com.manara.backend.course.integration.CourseAuthoringFixtures.modularCourse;
import static com.manara.backend.course.integration.CourseAuthoringFixtures.module;
import static com.manara.backend.course.integration.CourseAuthoringFixtures.moduleWithExam;
import static com.manara.backend.course.integration.CourseAuthoringFixtures.quiz;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * An administrator opening the whole curriculum to one learner, end to end — from the SQL they run
 * to what the learner is served.
 *
 * <p>The learner here is the one the override exists for: every lesson of the first module complete
 * and its exam never taken, so the sequence keeps the second module shut. The flag must open it,
 * and must not count anything as done that the learner has not done.
 */
class CurriculumUnlockTest extends AbstractCourseAuthoringTest {

    @Autowired LessonService lessonService;

    private InstructorCourseResponse course;
    private User learner;

    @BeforeEach
    void aLearnerStoppedByAnExamTheyNeverTook() {
        course = courseService.createCourse(instructorUser,
                modularCourse("Sequenced course", CourseStatus.PUBLISHED,
                        moduleWithExam("One", quiz("Exam one"), lesson("L1"), lesson("L2")),
                        module("Two", lesson("L3"), lesson("L4"))));
        learner = newStudentUser();
        enroll(learner, course.getId());
        complete(learner, "L1", "L2");
    }

    @Test
    @DisplayName("without the flag the next module stays shut behind the unpassed exam")
    void theSequenceHoldsByDefault() {
        var details = detailsFor(learner, course.getId());

        assertThat(moduleNamed(details, "Two").getLocked()).isTrue();
        assertThat(moduleNamed(details, "Two").getLessons()).allMatch(LessonResponse::getLocked);
        assertThatThrownBy(() -> lessonService.markLessonCompleted(learner, course.getId(), lessonId("L3")))
                .hasMessageContaining("error.lesson.locked");
    }

    @Test
    @DisplayName("the flag opens every module without completing the course or passing the exam")
    void theFlagOpensTheCurriculumAndNothingElse() {
        unlockCurriculum(learner, true);

        var details = detailsFor(learner, course.getId());

        assertThat(details.getModules()).noneMatch(LearnerModuleResponse::getLocked);
        assertThat(moduleNamed(details, "Two").getLessons()).noneMatch(LessonResponse::getLocked);
        assertThat(details.getNextLessonId()).isEqualTo(lessonId("L3"));
        assertThat(details.getProgress()).isEqualTo(50);
        assertThat(details.getCourseCompleted()).isFalse();
        assertThat(moduleNamed(details, "One").getQuiz().getState().getPassed()).isFalse();
        assertThat(moduleNamed(details, "One").getQuiz().getState().getAvailable()).isTrue();
        assertThat(cardFor(learner, course.getId()).getProgress()).isEqualTo(50);
    }

    @Test
    @DisplayName("an unlocked learner can study ahead, and finishing every lesson still leaves the exam owed")
    void studyingAheadDoesNotSkipTheExam() {
        unlockCurriculum(learner, true);

        lessonService.markLessonCompleted(learner, course.getId(), lessonId("L3"));
        var last = lessonService.markLessonCompleted(learner, course.getId(), lessonId("L4"));

        assertThat(last.getCourseProgress()).isEqualTo(100);
        assertThat(last.getCourseCompleted()).isFalse();
        assertThat(detailsFor(learner, course.getId()).getCourseCompleted()).isFalse();
    }

    @Test
    @DisplayName("the flag is per learner: a classmate in the same place is still held by the sequence")
    void theFlagBelongsToOneLearner() {
        User classmate = newStudentUser();
        enroll(classmate, course.getId());
        complete(classmate, "L1", "L2");

        unlockCurriculum(learner, true);

        assertThat(moduleNamed(detailsFor(classmate, course.getId()), "Two").getLocked()).isTrue();
    }

    @Test
    @DisplayName("clearing the flag restores the sequence and keeps what was completed meanwhile")
    void clearingTheFlagLosesNothing() {
        unlockCurriculum(learner, true);
        lessonService.markLessonCompleted(learner, course.getId(), lessonId("L3"));

        unlockCurriculum(learner, false);
        var details = detailsFor(learner, course.getId());

        assertThat(moduleNamed(details, "Two").getLocked()).isTrue();
        assertThat(details.getProgress()).isEqualTo(75);
    }

    @Test
    @DisplayName("the flag does not outlive the access: an expired entitlement still opens nothing")
    void expiredAccessStaysShut() {
        unlockCurriculum(learner, true);
        jdbcTemplate.update(
                "UPDATE course_entitlements SET expires_at = now() - interval '1 day' "
                        + "WHERE course_id = ? AND student_id = ?",
                course.getId(), studentProfileOf(learner).getId());

        var details = detailsFor(learner, course.getId());

        assertThat(details.getModules()).allMatch(LearnerModuleResponse::getLocked);
    }

    // --- helpers -------------------------------------------------------------

    /** Exactly what the migration's header tells an administrator to run. */
    private void unlockCurriculum(User studentUser, boolean unlocked) {
        int updated = jdbcTemplate.update("""
                UPDATE course_entitlements ce
                   SET curriculum_unlocked = ?, updated_at = now()
                  FROM students s JOIN users u ON u.id = s.user_id
                 WHERE ce.student_id = s.id
                   AND u.email = lower(?)
                   AND ce.course_id = ?
                """, unlocked, studentUser.getEmail(), course.getId());
        assertThat(updated).isOne();
    }

    private void complete(User studentUser, String... titles) {
        Student student = studentProfileOf(studentUser);
        List<String> wanted = List.of(titles);
        lessonRepository.findByCourseIdOrderByOrderIndexAsc(course.getId()).stream()
                .filter(l -> wanted.contains(l.getTitle()))
                .forEach(l -> completedLessonRepository.save(
                        CompletedLesson.builder().student(student).lesson(l).build()));
    }

    private Long lessonId(String title) {
        return lessonRepository.findByCourseIdOrderByOrderIndexAsc(course.getId()).stream()
                .filter(l -> l.getTitle().equals(title))
                .findFirst()
                .orElseThrow()
                .getId();
    }

    private static LearnerModuleResponse moduleNamed(CourseDetailsResponse details, String title) {
        return details.getModules().stream()
                .filter(m -> m.getTitle().equals(title))
                .findFirst()
                .orElseThrow();
    }
}
