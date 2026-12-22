// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.files.graphql.errors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import graphql.execution.ExecutionStepInfo;
import graphql.schema.GraphQLFieldDefinition;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.quarkus.security.AuthenticationCompletionException;
import io.quarkus.security.AuthenticationFailedException;
import io.quarkus.security.ForbiddenException;
import io.quarkus.security.UnauthorizedException;
import java.lang.reflect.InvocationTargetException;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.slf4j.Logger;

class ErrorLoggingEventingServiceTest {

  @Test
  void businessAndSecurityErrorsAreExpected() {
    assertThat(ErrorLoggingEventingService.isExpected(FilesGraphQLErrors.nodeNotFound("x")))
        .isTrue();
    assertThat(ErrorLoggingEventingService.isExpected(new UnauthorizedException("no"))).isTrue();
    assertThat(ErrorLoggingEventingService.isExpected(new ForbiddenException("no"))).isTrue();
    assertThat(ErrorLoggingEventingService.isExpected(new AuthenticationFailedException("no")))
        .isTrue();
    assertThat(
            ErrorLoggingEventingService.isExpected(
                new AuthenticationCompletionException("no", null)))
        .isTrue();
  }

  @Test
  void expectedErrorsStayExpectedThroughWrappers() {
    Throwable wrapped =
        new CompletionException(
            new ExecutionException(new InvocationTargetException(new UnauthorizedException("no"))));

    assertThat(ErrorLoggingEventingService.isExpected(wrapped)).isTrue();
  }

  @Test
  void anExpectedCauseBehindAnUnexpectedExceptionIsStillUnexpected() {
    assertThat(
            ErrorLoggingEventingService.isExpected(
                new IllegalStateException(FilesGraphQLErrors.nodeNotFound("x"))))
        .isFalse();
  }

  private static final String COUNTER = "carbonio.unexpected.exceptions";

  private static ExecutionStepInfo rootFieldStep(String resultKey, String fieldName) {
    ExecutionStepInfo query = mock(ExecutionStepInfo.class);
    when(query.hasParent()).thenReturn(false);
    ExecutionStepInfo field = mock(ExecutionStepInfo.class);
    GraphQLFieldDefinition definition = mock(GraphQLFieldDefinition.class);
    when(definition.getName()).thenReturn(fieldName);
    when(field.hasParent()).thenReturn(true);
    when(field.getParent()).thenReturn(query);
    when(field.getResultKey()).thenReturn(resultKey);
    when(field.getFieldDefinition()).thenReturn(definition);
    return field;
  }

  private static ExecutionStepInfo nestedStep(ExecutionStepInfo parent) {
    ExecutionStepInfo nested = mock(ExecutionStepInfo.class);
    when(nested.hasParent()).thenReturn(true);
    when(nested.getParent()).thenReturn(parent);
    return nested;
  }

  private static void record(
      ErrorLoggingEventingService.RequestErrorLog state, Throwable throwable, String path) {
    state.record("Op", path, throwable, rootFieldStep("op", "findNodes"));
  }

  private static ErrorLoggingEventingService.RequestErrorLog newState(
      Logger logger, MeterRegistry registry) {
    return new ErrorLoggingEventingService.RequestErrorLog(logger, () -> registry);
  }

  @Test
  void theSameSignatureIsLoggedOncePerRequest() {
    Logger logger = mock(Logger.class);
    var state = newState(logger, new SimpleMeterRegistry());

    for (int i = 0; i < 200; i++) {
      record(state, new IllegalArgumentException("limit"), "/a" + i);
    }

    verify(logger, times(1)).error(anyString(), eq("Op"), eq("/a0"), any(Throwable.class));
    verify(logger, never()).warn(anyString(), any(Object.class));
  }

  @Test
  void atMostFiveStackTracesAreLoggedThenOneWarnAndNothingElse() {
    Logger logger = mock(Logger.class);
    var state = newState(logger, new SimpleMeterRegistry());

    for (int i = 0; i < 7; i++) {
      record(state, new IllegalStateException("distinct-" + i), "/p" + i);
    }
    record(state, new IllegalStateException("distinct-0"), "/again");
    record(state, new IllegalStateException("distinct-9"), "/more");

    verify(logger, times(5)).error(anyString(), any(), any(), any(Throwable.class));
    verify(logger, times(1))
        .warn("Further unexpected errors in GraphQL operation '{}' are not logged", "Op");
    verifyNoMoreInteractions(logger);
  }

  @Test
  @Timeout(5)
  void aCauseCycleLongerThanOneTerminates() {
    Logger logger = mock(Logger.class);
    var state = newState(logger, new SimpleMeterRegistry());
    RuntimeException a = new RuntimeException("a");
    RuntimeException b = new RuntimeException("b", a);
    a.initCause(b);

    record(state, a, "/a");
    record(state, a, "/b");

    verify(logger, times(1)).error(anyString(), any(), any(), any(Throwable.class));
  }

  @Test
  void expectedErrorsAreLoggedAtDebugAndNeverCountTowardTheCap() {
    Logger logger = mock(Logger.class);
    var state = newState(logger, new SimpleMeterRegistry());

    for (int i = 0; i < 10; i++) {
      record(state, FilesGraphQLErrors.nodeNotFound("x" + i), "/e" + i);
    }
    record(state, new IllegalStateException("real"), "/r");

    verify(logger, times(10)).debug(anyString(), any(), any(), any());
    verify(logger, times(1)).error(anyString(), any(), any(), any(Throwable.class));
    verify(logger, never()).warn(anyString(), any(Object.class));
  }

  @Test
  void anUnexpectedErrorIsCountedWithTheRootFieldNameAndTheUnwrappedException() {
    var registry = new SimpleMeterRegistry();
    var state = newState(mock(Logger.class), registry);

    state.record(
        "Op",
        "/alias",
        new CompletionException(new IllegalStateException("boom")),
        rootFieldStep("alias", "findNodes"));

    assertThat(
            registry
                .get(COUNTER)
                .tags("api", "graphql", "call", "findNodes", "exception", "IllegalStateException")
                .counter()
                .count())
        .isEqualTo(1.0);
    assertThat(registry.getMeters()).hasSize(1);
  }

  @Test
  void expectedErrorsAreNotCounted() {
    var registry = new SimpleMeterRegistry();
    var state = newState(mock(Logger.class), registry);

    record(state, FilesGraphQLErrors.nodeNotFound("x"), "/a");
    record(state, new UnauthorizedException("no"), "/b");
    record(state, new ForbiddenException("no"), "/c");

    assertThat(registry.getMeters()).isEmpty();
  }

  @Test
  void aFailingBatchIsCountedOncePerRootFieldEvenBeyondTheLogCap() {
    var registry = new SimpleMeterRegistry();
    var state = newState(mock(Logger.class), registry);
    ExecutionStepInfo root = rootFieldStep("op", "findNodes");

    for (int i = 0; i < 50; i++) {
      state.record(
          "Op",
          "/op/" + i,
          new IllegalStateException("distinct-" + i),
          nestedStep(nestedStep(root)));
    }

    assertThat(registry.get(COUNTER).tags("call", "findNodes").counter().count()).isEqualTo(1.0);
  }

  @Test
  void eachRootFieldOfTheSameRequestIsCountedOnce() {
    var registry = new SimpleMeterRegistry();
    var state = newState(mock(Logger.class), registry);

    state.record("Op", "/a0", new IllegalStateException("x"), rootFieldStep("a0", "findNodes"));
    state.record("Op", "/a0", new IllegalStateException("y"), rootFieldStep("a0", "findNodes"));
    state.record("Op", "/a1", new IllegalStateException("x"), rootFieldStep("a1", "findNodes"));
    state.record("Op", "/m", new IllegalArgumentException("z"), rootFieldStep("m", "deleteNodes"));

    assertThat(
            registry
                .get(COUNTER)
                .tags("call", "findNodes", "exception", "IllegalStateException")
                .counter()
                .count())
        .isEqualTo(2.0);
    assertThat(
            registry
                .get(COUNTER)
                .tags("call", "deleteNodes", "exception", "IllegalArgumentException")
                .counter()
                .count())
        .isEqualTo(1.0);
  }

  @Test
  void aMissingRootFieldIsCountedAsUnknown() {
    var registry = new SimpleMeterRegistry();
    var state = newState(mock(Logger.class), registry);

    state.record("Op", "/x", new IllegalStateException("x"), null);

    assertThat(registry.get(COUNTER).tags("call", "UNKNOWN").counter().count()).isEqualTo(1.0);
  }

  @Test
  void aMissingRegistryDoesNotBreakTheLogging() {
    Logger logger = mock(Logger.class);
    var state = new ErrorLoggingEventingService.RequestErrorLog(logger, () -> null);

    record(state, new IllegalStateException("x"), "/a");

    verify(logger, times(1)).error(anyString(), any(), any(), any(Throwable.class));
  }
}
