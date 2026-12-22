// SPDX-FileCopyrightText: 2026 Zextras <https://www.zextras.com>
//
// SPDX-License-Identifier: AGPL-3.0-only

package com.zextras.carbonio.files.systemd;

final class MigrationProgress {

  private volatile long lastProgressNanos = System.nanoTime();
  private volatile String status = "Running database migrations";
  private volatile long backendPid = -1;

  void tick(String newStatus) {
    status = newStatus;
    lastProgressNanos = System.nanoTime();
  }

  long lastProgressNanos() {
    return lastProgressNanos;
  }

  String status() {
    return status;
  }

  void backendPid(long pid) {
    backendPid = pid;
  }

  long backendPid() {
    return backendPid;
  }
}
