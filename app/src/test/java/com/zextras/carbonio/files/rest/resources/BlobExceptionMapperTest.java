// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.files.rest.resources;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.zextras.carbonio.files.exceptions.NodeNotFoundException;
import com.zextras.carbonio.files.exceptions.ZipGenerationException;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.vertx.core.Context;
import io.vertx.core.http.HttpMethod;
import io.vertx.core.http.HttpServerRequest;
import io.vertx.core.http.impl.HttpServerRequestInternal;
import jakarta.ws.rs.NotFoundException;
import jakarta.ws.rs.core.Response;
import java.util.NoSuchElementException;
import java.util.concurrent.RejectedExecutionException;
import org.junit.jupiter.api.Test;

/**
 * Plain JUnit (NOT {@code @QuarkusTest}) unit test for {@link BlobExceptionMapper}'s {@code
 * RejectedExecutionException} -&gt; 503 branch: the dedicated transfer pool (see {@code
 * com.zextras.carbonio.files.config.TransferPool}) surfaces saturation (both its threads AND its
 * bounded queue full) as a {@link RejectedExecutionException} — see {@code TransferStreaming}'s
 * catch blocks and {@code BlobResource#upload}'s {@code runSubscriptionOn} — and this mapper must
 * turn that into a 503 Service Unavailable rather than the generic 500 the {@code else} branch
 * would otherwise produce, so a client sees a transient/retryable overload signal.
 *
 * <p>{@link com.zextras.carbonio.files.rest.TransferPoolSaturationIT} additionally proves this
 * end-to-end (a real download request against a saturated pool actually receives HTTP 503); this
 * test isolates just the exception -&gt; status mapping.
 */
class BlobExceptionMapperTest {

  @Test
  void rejectedExecutionExceptionMapsTo503() {
    BlobExceptionMapper mapper = new BlobExceptionMapper();

    Response response = mapper.toResponse(new RejectedExecutionException("pool saturated"));

    assertThat(response.getStatus()).isEqualTo(Response.Status.SERVICE_UNAVAILABLE.getStatusCode());
    assertThat(response.getEntity()).isEqualTo("503 Service Unavailable");
  }

  @Test
  void rejectedExecutionExceptionWrappedAsACauseAlsoMapsTo503() {
    // Some call paths (e.g. Mutiny's runSubscriptionOn on upload) may surface the rejection wrapped
    // in another throwable; the mapper unwraps exactly one getCause() level (see its class
    // javadoc).
    BlobExceptionMapper mapper = new BlobExceptionMapper();
    RuntimeException wrapper =
        new RuntimeException("subscription failed", new RejectedExecutionException("saturated"));

    Response response = mapper.toResponse(wrapper);

    assertThat(response.getStatus()).isEqualTo(Response.Status.SERVICE_UNAVAILABLE.getStatusCode());
  }

  private static final String COUNTER = "carbonio.unexpected.exceptions";

  private static BlobExceptionMapper mapper(
      MeterRegistry registry, String method, Object template) {
    HttpServerRequestInternal request = mock(HttpServerRequestInternal.class);
    Context context = mock(Context.class);
    when(request.method()).thenReturn(HttpMethod.valueOf(method));
    when(request.context()).thenReturn(context);
    when(context.getLocal("UrlPathTemplate")).thenReturn(template);
    BlobExceptionMapper mapper =
        new BlobExceptionMapper() {
          @Override
          HttpServerRequest currentRequest() {
            return request;
          }
        };
    mapper.registry = registry;
    return mapper;
  }

  @Test
  void aGenericFailureIsCountedWithTheMethodAndTheRouteTemplate() {
    var registry = new SimpleMeterRegistry();
    var mapper = mapper(registry, "POST", "/upload-to");

    Response response = mapper.toResponse(new NullPointerException("npe"));

    assertThat(response.getStatus()).isEqualTo(500);
    assertThat(
            registry
                .get(COUNTER)
                .tags("api", "rest", "call", "POST /upload-to", "exception", "NullPointerException")
                .counter()
                .count())
        .isEqualTo(1.0);
  }

  @Test
  void theExceptionTagIsTheUnwrappedCause() {
    var registry = new SimpleMeterRegistry();
    var mapper = mapper(registry, "GET", "/download/{id}");

    mapper.toResponse(new RuntimeException("wrapper", new IllegalStateException("inner")));

    assertThat(
            registry
                .get(COUNTER)
                .tags("call", "GET /download/{id}", "exception", "IllegalStateException")
                .counter()
                .count())
        .isEqualTo(1.0);
  }

  @Test
  void aMissingTemplateOrAnUnboundedMethodIsUnknown() {
    var registry = new SimpleMeterRegistry();

    mapper(registry, "GET", null).toResponse(new IllegalStateException("x"));
    mapper(registry, "PROPFIND", "/x").toResponse(new IllegalStateException("x"));
    new BlobExceptionMapperWithRegistry(registry).toResponse(new IllegalStateException("x"));

    assertThat(registry.get(COUNTER).tags("call", "UNKNOWN").counter().count()).isEqualTo(3.0);
  }

  @Test
  void theTemplateIsNormalizedLikeTheHttpServerUriTag() {
    var registry = new SimpleMeterRegistry();

    mapper(registry, "GET", "files/{id}/").toResponse(new IllegalStateException("x"));

    assertThat(registry.get(COUNTER).tags("call", "GET /files/{id}").counter().count())
        .isEqualTo(1.0);
  }

  @Test
  void handledFailuresAreNotCounted() {
    var registry = new SimpleMeterRegistry();
    var mapper = mapper(registry, "GET", "/download/{id}");

    mapper.toResponse(new NodeNotFoundException());
    mapper.toResponse(new NoSuchElementException("x"));
    mapper.toResponse(new IllegalArgumentException("x"));
    mapper.toResponse(new NotFoundException());
    mapper.toResponse(new RejectedExecutionException("x"));
    mapper.toResponse(new ZipGenerationException("x"));

    assertThat(registry.getMeters()).isEmpty();
  }

  private static final class BlobExceptionMapperWithRegistry extends BlobExceptionMapper {

    BlobExceptionMapperWithRegistry(MeterRegistry registry) {
      this.registry = registry;
    }

    @Override
    HttpServerRequest currentRequest() {
      return null;
    }
  }
}
