// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.files.rest.services;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.quarkus.runtime.StartupEvent;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.event.Observes;
import jakarta.inject.Inject;
import java.util.List;

@ApplicationScoped
public class UploadMetrics {

  public static final String UPLOADS = "carbonio.files.uploads";
  public static final String URI_UPLOAD = "/upload";
  public static final String URI_UPLOAD_VERSION = "/upload/version";

  private final MeterRegistry meterRegistry;

  @Inject
  public UploadMetrics(MeterRegistry meterRegistry) {
    this.meterRegistry = meterRegistry;
  }

  void registerAtStartup(@Observes StartupEvent event) {
    List.of(URI_UPLOAD, URI_UPLOAD_VERSION).forEach(this::counter);
  }

  private Counter counter(String uri) {
    return meterRegistry.counter(UPLOADS, "uri", uri);
  }
}
