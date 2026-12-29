/*
 *  This file is part of AndroidIDE.
 *
 *  AndroidIDE is free software: you can redistribute it and/or modify
 *  it under the terms of the GNU General Public License as published by
 *  the Free Software Foundation, either version 3 of the License, or
 *  (at your option) any later version.
 *
 *  AndroidIDE is distributed in the hope that it will be useful,
 *  but WITHOUT ANY WARRANTY; without even the implied warranty of
 *  MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 *  GNU General Public License for more details.
 *
 *  You should have received a copy of the GNU General Public License
 *   along with AndroidIDE.  If not, see <https://www.gnu.org/licenses/>.
 */

package com.itsaky.androidide.logsender.utils;

import static com.itsaky.androidide.logsender.LogSender.PACKAGE_ANDROIDIDE;

import android.app.BackgroundServiceStartNotAllowedException;
import android.app.ForegroundServiceStartNotAllowedException;
import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build.VERSION;
import android.os.Build.VERSION_CODES;
import com.itsaky.androidide.logsender.LogSender;
import com.itsaky.androidide.logsender.LogSenderService;

/**
 * Content providers are loaded before the application class is created. {@link LogSenderInstaller}
 * is used to install {@link LogSender} on application start.
 *
 * <p>{@link LogSenderInstaller} automatically sets up the LogSender code that runs in the main app
 * process.
 *
 * @author Akash Yadav
 * @see <a
 *     href="https://github.com/square/leakcanary/blob/main/leakcanary-object-watcher-android/src/main/java/leakcanary/internal/MainProcessAppWatcherInstaller.kt">MainProcessAppWatcherInstaller</a>
 */
public class LogSenderInstaller extends ContentProvider {

  @Override
  public boolean onCreate() {
    final Context context = getContext();
    if (context == null || PACKAGE_ANDROIDIDE.equals(context.getPackageName())) {
      // do not send logs to self
      return true;
    }

    try {
      final Intent intent = new Intent(context, LogSenderService.class);
      intent.setAction(LogSenderService.ACTION_START_SERVICE);

      if (VERSION.SDK_INT >= VERSION_CODES.O) {
        context.startForegroundService(intent);
      } else {
        context.startService(intent);
      }
    } catch (Exception e) {
      // starting a foreground or background service from the background is restricted on modern
      // Android
      if (isServiceStartNotAllowed(e)) {
        Logger.warn("Failed to start LogSenderService from background", e);
        return true;
      }

      throw new RuntimeException(e);
    }
    return true;
  }

  private static boolean isServiceStartNotAllowed(Exception e) {
    if (VERSION.SDK_INT >= VERSION_CODES.S
        && (e instanceof ForegroundServiceStartNotAllowedException
            || e instanceof BackgroundServiceStartNotAllowedException)) {
      return true;
    }

    return e instanceof IllegalStateException;
  }

  @Override
  public Cursor query(
      Uri uri, String[] projection, String selection, String[] selectionArgs, String sortOrder) {
    return null;
  }

  @Override
  public String getType(Uri uri) {
    return null;
  }

  @Override
  public Uri insert(Uri uri, ContentValues values) {
    return null;
  }

  @Override
  public int delete(Uri uri, String selection, String[] selectionArgs) {
    return 0;
  }

  @Override
  public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) {
    return 0;
  }
}
