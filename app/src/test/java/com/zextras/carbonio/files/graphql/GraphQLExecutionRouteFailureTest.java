// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.files.graphql;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.quarkus.security.ForbiddenException;
import io.quarkus.security.UnauthorizedException;
import io.vertx.core.http.HttpServerResponse;
import io.vertx.ext.web.RoutingContext;
import java.util.concurrent.CompletionException;
import java.util.concurrent.RejectedExecutionException;
import org.junit.jupiter.api.Test;

class GraphQLExecutionRouteFailureTest {

  private static final String COUNTER = "carbonio.unexpected.exceptions";

  private static RoutingContext failing(Throwable failure, boolean headWritten) {
    RoutingContext ctx = mock(RoutingContext.class);
    HttpServerResponse response = mock(HttpServerResponse.class);
    when(ctx.failure()).thenReturn(failure);
    when(ctx.statusCode()).thenReturn(500);
    when(ctx.response()).thenReturn(response);
    when(response.headWritten()).thenReturn(headWritten);
    when(response.setStatusCode(anyInt())).thenReturn(response);
    return ctx;
  }

  @Test
  void anUnexpectedFailureAnsweredWithAnEmptyServerErrorIsCountedAsUnknown() {
    var registry = new SimpleMeterRegistry();
    RoutingContext ctx = failing(new CompletionException(new IllegalStateException("boom")), false);

    GraphQLExecutionRoute.endWithoutBody(ctx, registry);

    assertThat(
            registry
                .get(COUNTER)
                .tags("api", "graphql", "call", "UNKNOWN", "exception", "IllegalStateException")
                .counter()
                .count())
        .isEqualTo(1.0);
    verify(ctx.response()).end();
  }

  @Test
  void failuresQuarkusAnswersItselfAreNotCounted() {
    var registry = new SimpleMeterRegistry();

    GraphQLExecutionRoute.endWithoutBody(failing(new UnauthorizedException("no"), false), registry);
    GraphQLExecutionRoute.endWithoutBody(failing(new ForbiddenException("no"), false), registry);
    GraphQLExecutionRoute.endWithoutBody(
        failing(new RejectedExecutionException("full"), false), registry);

    assertThat(registry.getMeters()).isEmpty();
  }

  @Test
  void aFailureAfterTheResponseHeadWasWrittenIsNotCounted() {
    var registry = new SimpleMeterRegistry();

    GraphQLExecutionRoute.endWithoutBody(
        failing(new IllegalStateException("late"), true), registry);

    assertThat(registry.getMeters()).isEmpty();
  }
}
