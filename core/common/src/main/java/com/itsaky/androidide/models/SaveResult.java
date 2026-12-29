/************************************************************************************
 * This file is part of AndroidIDE.
 *
 * AndroidIDE is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * AndroidIDE is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with AndroidIDE.  If not, see <https://www.gnu.org/licenses/>.
 *
 **************************************************************************************/
package com.itsaky.androidide.models;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/** Result obtained when files are saved */
public final class SaveResult {

  /** Details about a file that failed to save. */
  public static final class FailedFile {

    @NonNull public final File file;
    @Nullable public final Throwable error;

    public FailedFile(@NonNull File file, @Nullable Throwable error) {
      this.file = Objects.requireNonNull(file, "file must not be null");
      this.error = error;
    }
  }

  /** Were any Gradle files saved? */
  public boolean gradleSaved = false;

  /** Were any XML files saved? */
  public boolean xmlSaved = false;

  private final List<FailedFile> failedFiles = new ArrayList<>();

  public SaveResult() {}

  public SaveResult(boolean gradleSaved, boolean xmlSaved) {
    this.gradleSaved = gradleSaved;
    this.xmlSaved = xmlSaved;
  }

  /** Record a file that failed to save. */
  public void addFailedFile(@NonNull File file, @Nullable Throwable error) {
    failedFiles.add(new FailedFile(file, error));
  }

  /** Returns an unmodifiable list of files that failed to save. */
  @NonNull
  public List<FailedFile> getFailedFiles() {
    return Collections.unmodifiableList(failedFiles);
  }

  /** Returns true if one or more files failed to save. */
  public boolean hasFailures() {
    return !failedFiles.isEmpty();
  }

  /** Returns true if zero files failed to save. */
  public boolean isAllSaved() {
    return failedFiles.isEmpty();
  }
}
