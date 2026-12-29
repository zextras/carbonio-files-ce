// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.files.metrics;

import com.zextras.carbonio.quarkus.extensions.metrics.core.UsageGauges;
import io.micrometer.core.instrument.Tags;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

final class CapturingUsageGauges implements UsageGauges {

  record Definition(
      String description, String baseUnit, List<String> tagKeys, Supplier<?> supplier) {}

  private final Map<String, Definition> definitions = new LinkedHashMap<>();

  Map<String, Definition> definitions() {
    return definitions;
  }

  Number value(String name) {
    return (Number) definitions.get(name).supplier().get();
  }

  @SuppressWarnings("unchecked")
  Map<Tags, Number> rows(String name) {
    return (Map<Tags, Number>) definitions.get(name).supplier().get();
  }

  Map<Map<String, String>, Long> rowsByTags(String name) {
    Map<Map<String, String>, Long> byTags = new LinkedHashMap<>();
    rows(name)
        .forEach(
            (tags, number) -> {
              Map<String, String> asMap = new LinkedHashMap<>();
              tags.forEach(tag -> asMap.put(tag.getKey(), tag.getValue()));
              byTags.put(asMap, number.longValue());
            });
    return byTags;
  }

  static Map<String, String> tags(String... keyValues) {
    Map<String, String> tags = new LinkedHashMap<>();
    for (int i = 0; i < keyValues.length; i += 2) {
      tags.put(keyValues[i], keyValues[i + 1]);
    }
    return tags;
  }

  @Override
  public GaugeBuilder gauge(String name) {
    return new GaugeBuilder() {
      private String description;
      private String baseUnit;

      @Override
      public GaugeBuilder description(String d) {
        description = d;
        return this;
      }

      @Override
      public GaugeBuilder baseUnit(String u) {
        baseUnit = u;
        return this;
      }

      @Override
      public void value(Supplier<? extends Number> s) {
        definitions.put(name, new Definition(description, baseUnit, List.of(), s));
      }
    };
  }

  @Override
  public MultiGaugeBuilder multiGauge(String name) {
    return new MultiGaugeBuilder() {
      private String description;
      private String baseUnit;
      private List<String> tagKeys = List.of();

      @Override
      public MultiGaugeBuilder description(String d) {
        description = d;
        return this;
      }

      @Override
      public MultiGaugeBuilder baseUnit(String u) {
        baseUnit = u;
        return this;
      }

      @Override
      public MultiGaugeBuilder tagKeys(String... keys) {
        tagKeys = List.of(keys);
        return this;
      }

      @Override
      public void rows(Supplier<? extends Map<Tags, ? extends Number>> s) {
        definitions.put(name, new Definition(description, baseUnit, tagKeys, s));
      }
    };
  }
}
