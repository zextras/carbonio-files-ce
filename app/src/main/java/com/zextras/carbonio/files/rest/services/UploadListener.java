// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.files.rest.services;

/**
 * CE extension seam invoked after every successful upload, whoever the requester is. CE registers
 * no listeners, so this is a no-op fan-out. The Advanced edition registers a listener via any
 * {@code @ApplicationScoped} bean implementing this interface.
 */
public interface UploadListener {

  /** Notifies that the upload of a new file completed. */
  void onNewFileUploaded();

  /** Notifies that the upload of a new version of an existing file completed. */
  void onNewVersionUploaded();
}
