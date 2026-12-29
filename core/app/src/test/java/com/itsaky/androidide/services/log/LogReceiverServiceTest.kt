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

package com.itsaky.androidide.services.log

import android.app.Application
import android.content.Intent
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class LogReceiverServiceTest {

  @Test
  fun testOnBindRejectsNonSelfUidForLogConsumerAndResetsOnUnbind() {
    val controller = Robolectric.buildService(LogReceiverService::class.java).create()
    val service = controller.get()
    service.isLogSenderEnabled = { true }
    service.myUidProvider = { 10000 }

    val consumerIntent = Intent(LogReceiverService.ACTION_CONNECT_LOG_CONSUMER)

    try {
      // Non-self UID is rejected
      service.callingUidProvider = { 10001 }
      assertNull(service.onBind(consumerIntent))

      // Self UID is accepted
      service.callingUidProvider = { 10000 }
      assertNotNull(service.onBind(consumerIntent))

      // Second concurrent consumer bind is rejected while bound
      assertNull(service.onBind(consumerIntent))

      // Unbinding resets isBoundToConsumer so self UID can rebind
      service.onUnbind(consumerIntent)
      assertNotNull(service.onBind(consumerIntent))
    } finally {
      controller.destroy()
    }
  }
}
