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

package com.itsaky.androidide.logsender;

import static com.google.common.truth.Truth.assertThat;

import android.app.Notification;
import android.app.Service;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.android.controller.ServiceController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.Implementation;
import org.robolectric.annotation.Implements;
import org.robolectric.shadows.ShadowContextWrapper;

@RunWith(RobolectricTestRunner.class)
public class LogSenderServiceTest {

  @Implements(Service.class)
  public static class CapturingShadowService extends ShadowContextWrapper {
    static int capturedForegroundType = -1;
    static boolean twoArgStartForegroundCalled = false;
    static boolean threeArgStartForegroundCalled = false;
    static boolean stoppedBySelf = false;
    static boolean superOnDestroyCalled = false;
    static RuntimeException startForegroundFailure = null;

    static void reset() {
      capturedForegroundType = -1;
      twoArgStartForegroundCalled = false;
      threeArgStartForegroundCalled = false;
      stoppedBySelf = false;
      superOnDestroyCalled = false;
      startForegroundFailure = null;
    }

    @Implementation
    protected void startForeground(int id, Notification notification) {
      twoArgStartForegroundCalled = true;
      if (startForegroundFailure != null) {
        throw startForegroundFailure;
      }
    }

    @Implementation(minSdk = 29)
    protected void startForeground(int id, Notification notification, int foregroundServiceType) {
      threeArgStartForegroundCalled = true;
      capturedForegroundType = foregroundServiceType;
      if (startForegroundFailure != null) {
        throw startForegroundFailure;
      }
    }

    @Implementation
    protected void stopSelf() {
      stoppedBySelf = true;
    }

    @Implementation
    protected void onDestroy() {
      superOnDestroyCalled = true;
    }
  }

  @Before
  public void setUp() {
    CapturingShadowService.reset();
  }

  @Test
  @Config(sdk = 34, shadows = CapturingShadowService.class)
  public void onCreate_usesDataSyncForegroundServiceType_onApi34() {
    ServiceController<LogSenderService> controller =
        Robolectric.buildService(LogSenderService.class);
    controller.create().get();

    assertThat(CapturingShadowService.threeArgStartForegroundCalled).isTrue();
    assertThat(CapturingShadowService.twoArgStartForegroundCalled).isFalse();
    assertThat(CapturingShadowService.capturedForegroundType)
        .isEqualTo(ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
    assertThat(CapturingShadowService.stoppedBySelf).isFalse();
  }

  @Test
  @Config(sdk = 28, shadows = CapturingShadowService.class)
  public void onCreate_usesTwoArgStartForeground_belowApi29() {
    ServiceController<LogSenderService> controller =
        Robolectric.buildService(LogSenderService.class);
    controller.create().get();

    assertThat(CapturingShadowService.twoArgStartForegroundCalled).isTrue();
    assertThat(CapturingShadowService.threeArgStartForegroundCalled).isFalse();
    assertThat(CapturingShadowService.stoppedBySelf).isFalse();
  }

  @Test
  @Config(sdk = 34, shadows = CapturingShadowService.class)
  public void onCreate_stopsSelfWithoutCrashing_whenStartForegroundThrows() {
    CapturingShadowService.startForegroundFailure =
        new SecurityException("Missing FOREGROUND_SERVICE_DATA_SYNC");

    ServiceController<LogSenderService> controller =
        Robolectric.buildService(LogSenderService.class);
    LogSenderService service = controller.create().get();

    assertThat(CapturingShadowService.stoppedBySelf).isTrue();
    int result = service.onStartCommand(new Intent(LogSenderService.ACTION_START_SERVICE), 0, 1);
    assertThat(result).isEqualTo(Service.START_NOT_STICKY);
  }

  @Test
  @Config(sdk = 34, shadows = CapturingShadowService.class)
  public void onStartCommand_handlesNullIntentAndNullAction_withoutNpe() {
    ServiceController<LogSenderService> controller =
        Robolectric.buildService(LogSenderService.class);
    LogSenderService service = controller.create().get();

    int nullIntentResult = service.onStartCommand(null, 0, 1);
    assertThat(nullIntentResult).isEqualTo(Service.START_NOT_STICKY);

    int nullActionResult = service.onStartCommand(new Intent(), 0, 2);
    assertThat(nullActionResult).isEqualTo(Service.START_NOT_STICKY);
  }

  @Test
  @Config(sdk = 34, shadows = CapturingShadowService.class)
  public void onDestroy_callsSuperOnDestroy_whenNotBound() {
    ServiceController<LogSenderService> controller =
        Robolectric.buildService(LogSenderService.class);
    controller.create();
    controller.destroy();

    assertThat(CapturingShadowService.superOnDestroyCalled).isTrue();
  }
}
