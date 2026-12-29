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

import static com.google.common.truth.Truth.assertThat;

import android.app.BackgroundServiceStartNotAllowedException;
import android.app.ForegroundServiceStartNotAllowedException;
import android.content.ComponentName;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.Intent;
import android.content.pm.ProviderInfo;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
public class LogSenderInstallerTest {

  private static class ThrowingServiceContext extends ContextWrapper {
    private final RuntimeException exceptionToThrow;

    ThrowingServiceContext(Context base, RuntimeException exceptionToThrow) {
      super(base);
      this.exceptionToThrow = exceptionToThrow;
    }

    @Override
    public String getPackageName() {
      return "com.example.userapp";
    }

    @Override
    public ComponentName startForegroundService(Intent service) {
      throw exceptionToThrow;
    }

    @Override
    public ComponentName startService(Intent service) {
      throw exceptionToThrow;
    }
  }

  private boolean runInstallerWithException(RuntimeException exception) {
    LogSenderInstaller installer = new LogSenderInstaller();
    ProviderInfo info = new ProviderInfo();
    info.authority = "com.example.userapp.logsender-installer";
    Context ctx = new ThrowingServiceContext(RuntimeEnvironment.getApplication(), exception);
    installer.attachInfo(ctx, info);
    return installer.onCreate();
  }

  @Test
  @Config(sdk = 34)
  public void onCreate_catchesForegroundServiceStartNotAllowedException() {
    boolean created =
        runInstallerWithException(
            new ForegroundServiceStartNotAllowedException("Background launch restricted"));
    assertThat(created).isTrue();
  }

  @Test
  @Config(sdk = 34)
  public void onCreate_catchesBackgroundServiceStartNotAllowedException() {
    boolean created =
        runInstallerWithException(
            new BackgroundServiceStartNotAllowedException("Background launch restricted"));
    assertThat(created).isTrue();
  }

  @Test
  @Config(sdk = 30)
  public void onCreate_catchesIllegalStateException_onPreApi31() {
    boolean created =
        runInstallerWithException(
            new IllegalStateException("Not allowed to start service: app is in background"));
    assertThat(created).isTrue();
  }
}
