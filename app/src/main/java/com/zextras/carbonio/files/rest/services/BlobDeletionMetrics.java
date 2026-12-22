// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.files.rest.services;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.quarkus.runtime.Startup;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.util.concurrent.atomic.AtomicLong;

@Startup
@ApplicationScoped
public class BlobDeletionMetrics {

  public static final String DELETED = "carbonio.files.blobs.deleted";
  public static final String PENDING_DELETION = "carbonio.files.blobs.pending.deletion";

  private final MeterRegistry registry;
  private final Counter deleted;
  private final Counter failed;
  private final Counter unknown;
  private final Counter abandoned;
  private final AtomicLong pending = new AtomicLong();
  private volatile boolean pendingRegistered;

  @Inject
  public BlobDeletionMetrics(MeterRegistry registry) {
    this.registry = registry;
    this.deleted = counter("deleted");
    this.failed = counter("failed");
    this.unknown = counter("unknown");
    this.abandoned = counter("abandoned");
  }

  public void deleted(long blobs) {
    deleted.increment(blobs);
  }

  public void failed(long blobs) {
    failed.increment(blobs);
  }

  public void unknown(long blobs) {
    unknown.increment(blobs);
  }

  public void abandoned(long blobs) {
    abandoned.increment(blobs);
  }

  public synchronized void pendingDeletion(long blobs) {
    pending.set(blobs);
    if (!pendingRegistered) {
      Gauge.builder(PENDING_DELETION, pending, AtomicLong::get)
          .description("Blobs tombstoned and waiting for the purge, as seen by its last run")
          .register(registry);
      pendingRegistered = true;
    }
  }

  private Counter counter(String outcome) {
    return Counter.builder(DELETED)
        .description("Blobs by the outcome of a deletion attempt on the storage")
        .tag("outcome", outcome)
        .register(registry);
  }
}
