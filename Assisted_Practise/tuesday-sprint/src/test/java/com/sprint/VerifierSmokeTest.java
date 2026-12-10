package com.sprint;

import net.jqwik.api.ForAll;
import net.jqwik.api.Property;
import org.junit.jupiter.api.Test;

import java.util.concurrent.StructuredTaskScope;
import java.util.concurrent.StructuredTaskScope.Joiner;

import static org.assertj.core.api.Assertions.assertThat;

class VerifierSmokeTest {

    // 1. Verifies JUnit 5 + Java 25 StructuredTaskScope (--enable-preview)
    @Test
    void verifyJava25StructuredConcurrencyWorks() throws Exception {
        try (var scope = StructuredTaskScope.open(Joiner.<String>awaitAllSuccessfulOrThrow())) {
            var task1 = scope.fork(() -> "Vector");
            var task2 = scope.fork(() -> "Keyword");
            scope.join();

            assertThat(task1.get() + "+" + task2.get()).isEqualTo("Vector+Keyword");
        }
    }

    // 2. Verifies jqwik Property-Based Testing Engine runs alongside JUnit 5
    @Property
    void verifyJqwikRuns(@ForAll int a, @ForAll int b) {
        assertThat(a + b).isEqualTo(b + a);
    }
}
