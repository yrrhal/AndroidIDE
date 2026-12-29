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

package com.itsaky.androidide.app

import com.google.common.truth.Truth.assertThat
import com.itsaky.androidide.buildinfo.BuildInfo
import org.junit.Test

class BaseApplicationUrlsTest {

  @Test
  fun buildInfoUrls_pointToMaintainedRepository() {
    assertThat(BuildInfo.REPO_OWNER).isEqualTo("yrrhal")
    assertThat(BuildInfo.REPO_URL).isEqualTo("https://github.com/yrrhal/AndroidIDE")
    assertThat(BuildInfo.PROJECT_SITE).isEqualTo("https://github.com/yrrhal/AndroidIDE")
    assertThat(BuildInfo.DOCS_URL)
      .isEqualTo("https://github.com/yrrhal/AndroidIDE/blob/dev/README.md")
  }

  @Test
  fun baseApplicationUrls_delegateToBuildInfo() {
    assertThat(BaseApplication.DOCS_URL).isEqualTo(BuildInfo.DOCS_URL)
    assertThat(BaseApplication.CONTRIBUTOR_GUIDE_URL)
      .isEqualTo("https://github.com/yrrhal/AndroidIDE/blob/dev/CONTRIBUTING.md")
  }
}
