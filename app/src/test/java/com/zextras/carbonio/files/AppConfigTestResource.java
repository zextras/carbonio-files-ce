// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.files;

import io.quarkus.test.common.QuarkusTestResourceLifecycleManager;
import java.util.HashMap;
import java.util.Map;

/**
 * Launches the app under test with {@code application-config.*} values already in the Consul KV it
 * reads at boot. Each init arg is a dash-shaped own-service key ({@code max-uploadable-size-in-mb},
 * {@code max-number-of-versions}, ...) and its value. Use it with the scope restricted to the
 * class, so the class gets its own launch and the value never reaches another class:
 *
 * <pre>
 * &#64;WithTestResource(
 *     value = AppConfigTestResource.class,
 *     initArgs = &#64;ResourceArg(name = "max-uploadable-size-in-mb", value = "0"),
 *     scope = TestResourceScope.RESTRICTED_TO_CLASS)
 * </pre>
 */
public class AppConfigTestResource implements QuarkusTestResourceLifecycleManager {

  private final Map<String, String> config = new HashMap<>();

  @Override
  public void init(Map<String, String> initArgs) {
    config.putAll(initArgs);
  }

  @Override
  public Map<String, String> start() {
    new FilesStackTestResource().start();
    config.forEach(FilesStackTestResource::setApplicationConfigOverride);
    return Map.of();
  }

  @Override
  public void stop() {
    FilesStackTestResource.clearApplicationConfigOverrides();
  }
}
