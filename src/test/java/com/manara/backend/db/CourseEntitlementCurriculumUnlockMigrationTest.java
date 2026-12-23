package com.manara.backend.db;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * V18: {@code course_entitlements.curriculum_unlocked} exists, is NOT NULL, and unlocks nobody.
 *
 * <p>The context starting at all is part of the evidence: it runs under {@code ddl-auto=validate},
 * so the {@code CourseEntitlement} mapping and the column agree.
 */
class CourseEntitlementCurriculumUnlockMigrationTest extends AbstractPostgresBackedTest {

    @Autowired JdbcTemplate jdbc;

    @Test
    @DisplayName("V18 is applied, and the column is a NOT NULL boolean defaulting to false")
    void theColumnIsShapedAsIntended() {
        assertThat(jdbc.queryForObject(
                "SELECT success FROM flyway_schema_history WHERE version = '18'", Boolean.class))
                .isTrue();

        assertThat(jdbc.queryForObject(column("data_type"), String.class)).isEqualTo("boolean");
        assertThat(jdbc.queryForObject(column("is_nullable"), String.class)).isEqualTo("NO");
        assertThat(jdbc.queryForObject(column("column_default"), String.class)).isEqualTo("false");
    }

    private static String column(String attribute) {
        return "SELECT " + attribute + """
                 FROM information_schema.columns
                WHERE table_schema = 'public' AND table_name = 'course_entitlements'
                  AND column_name = 'curriculum_unlocked'
                """;
    }
}
