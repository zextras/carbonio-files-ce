// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.files.metrics;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.util.Collection;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

public final class DependencyRequests {

  public static final String NAME = "carbonio.files.dependency.requests";

  private static final String DESCRIPTION =
      "Calls Files makes to an external service, by dependency and operation";

  private final Map<String, Timer> timers = new ConcurrentHashMap<>();
  private final MeterRegistry registry;
  private final String dependency;

  public DependencyRequests(
      MeterRegistry registry, String dependency, Collection<String> operations) {
    this.registry = registry;
    this.dependency = dependency;
    for (String operation : operations) {
      for (String outcome : new String[] {"success", "failure"}) {
        timers.put(key(operation, outcome), timer(operation, outcome));
      }
    }
  }

  public interface Call<T, E extends Exception> {
    T run() throws E;
  }

  public <T, E extends Exception> T time(String operation, Call<T, E> call) throws E {
    long start = System.nanoTime();
    boolean success = false;
    try {
      T result = call.run();
      success = true;
      return result;
    } finally {
      record(operation, success, System.nanoTime() - start);
    }
  }

  public void record(String operation, boolean success, long nanos) {
    String outcome = success ? "success" : "failure";
    timers
        .computeIfAbsent(key(operation, outcome), k -> timer(operation, outcome))
        .record(nanos, TimeUnit.NANOSECONDS);
  }

  private Timer timer(String operation, String outcome) {
    return Timer.builder(NAME)
        .description(DESCRIPTION)
        .tag("dependency", dependency)
        .tag("operation", operation)
        .tag("outcome", outcome)
        .register(registry);
  }

  private static String key(String operation, String outcome) {
    return operation + '/' + outcome;
  }
}
