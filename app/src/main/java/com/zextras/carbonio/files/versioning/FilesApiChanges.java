// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.files.versioning;

import com.zextras.carbonio.quarkus.extensions.apiversioning.ApiChange;
import com.zextras.carbonio.quarkus.extensions.apiversioning.ApiVersion;

@ApiChange(
    since = ApiVersion.CURRENT,
    description =
        "Introduce API versioning: declared statuses and error codes, /versions and the version"
            + " header in the contract docs")
@ApiChange(
    since = ApiVersion.CURRENT,
    description =
        "Sharing policy (CO-4496): createShare, updateShares, createCollaborationLink, createLink"
            + " and updateLink fail with SHARING_TYPE_DISABLED, and POST /internal/links with 403"
            + " {code, sharingType}, when the caller's account-shares-enabled,"
            + " collaboration-links-enabled or public-links-enabled switch is off; adds GET /config"
            + " and the /admin/config endpoints")
final class FilesApiChanges {}
