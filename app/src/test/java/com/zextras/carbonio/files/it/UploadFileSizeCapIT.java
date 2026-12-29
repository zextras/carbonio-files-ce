// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.files.it;

import com.zextras.carbonio.files.AppConfigTestResource;
import com.zextras.carbonio.files.FilesStackTestResource;
import com.zextras.carbonio.files.it.support.AbstractFilesIT;
import io.quarkus.test.common.ResourceArg;
import io.quarkus.test.common.TestResourceScope;
import io.quarkus.test.common.WithTestResource;
import io.restassured.response.Response;
import java.nio.charset.StandardCharsets;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Config-split sibling of {@link UploadFileApiIT} (Batch D / D3 of the acceptance-to-Quarkus-tests
 * plan): carries the ONE scenario that needs {@code application-config.max-uploadable-size-in-mb}
 * capped to {@code 0}.
 *
 * <p>The cap is in the Consul KV before the app launches ({@code AppConfigTestResource}, restricted
 * to this class), so nothing waits for the live config to change.
 */
@WithTestResource(
    value = AppConfigTestResource.class,
    initArgs = @ResourceArg(name = "max-uploadable-size-in-mb", value = "0"),
    scope = TestResourceScope.RESTRICTED_TO_CLASS)
class UploadFileSizeCapIT extends AbstractFilesIT {

  private static final String REQUESTER_ID = "aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa";
  private static final String REQUESTER_COOKIE = "ZM_AUTH_TOKEN=fake-token";

  @BeforeAll
  static void registerUsers() {
    FilesStackTestResource.getUserManagementService().registerToken("fake-token", REQUESTER_ID);
  }

  @Test
  void givenABodyOverTheConfiguredSizeCapUploadShouldReturn413() {
    // Given — a 0MB cap (applied at launch) + a tiny (few-byte) body: BlobController
    // rejects based on Content-Length alone, before reading any body bytes.
    byte[] oversizedBody = "over the 0MB cap".getBytes(StandardCharsets.UTF_8);

    // When
    Response response = upload(null, null, oversizedBody, "big.bin", REQUESTER_COOKIE);

    // Then
    Assertions.assertThat(response.getStatusCode()).isEqualTo(413);
    Assertions.assertThat(response.getBody().asString()).isEqualTo("413 Request Entity Too Large");
  }
}
