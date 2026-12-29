/*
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
 */
package com.itsaky.androidide.managers;

import androidx.annotation.NonNull;
import com.blankj.utilcode.util.FileUtils;
import com.blankj.utilcode.util.ResourceUtils;
import com.itsaky.androidide.app.BaseApplication;
import com.itsaky.androidide.app.configuration.IDEBuildConfigProvider;
import com.itsaky.androidide.app.configuration.IJdkDistributionProvider;
import com.itsaky.androidide.buildinfo.BuildInfo;
import com.itsaky.androidide.utils.Environment;
import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.FileReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Properties;
import java.util.concurrent.CompletableFuture;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import kotlin.io.ConstantsKt;
import kotlin.io.FilesKt;
import org.jetbrains.annotations.Contract;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public class ToolsManager {

  private static final Logger LOG = LoggerFactory.getLogger(ToolsManager.class);

  public static String COMMON_ASSET_DATA_DIR = "data/common";
  public static final String LOCAL_MAVEN_REPO_ARCHIVE = "maven-repo.zip";
  static final String VERSION_STAMP_FILE = ".version";
  static final String INIT_SCRIPT_VERSION_FILE = "init.gradle.version";

  public static void init(@NonNull BaseApplication app, Runnable onFinish) {

    if (!IDEBuildConfigProvider.getInstance().supportsCpuAbi()) {
      LOG.error("Device not supported");
      return;
    }

    CompletableFuture.runAsync(
            () -> {
              // Load installed JDK distributions
              IJdkDistributionProvider.getInstance().loadDistributions();

              writeNoMediaFile();
              extractAapt2();
              extractToolingApi();
              extractAndroidJar();
              extractLocalMavenRepo(app);
              extractColorScheme(app);
              writeInitScript();

              deleteIdeenv();
            })
        .whenComplete(
            (__, error) -> {
              if (error != null) {
                LOG.error("Error extracting tools", error);
              }

              if (onFinish != null) {
                onFinish.run();
              }
            });
  }

  private static void extractColorScheme(final BaseApplication app) {
    final var defPath = "editor/schemes";
    final var dir = new File(Environment.ANDROIDIDE_UI, defPath);
    try {
      for (final String asset : app.getAssets().list(defPath)) {

        final var prop = new File(dir, asset + "/" + "scheme.prop");
        if (prop.exists()
            && !shouldExtractScheme(app, new File(dir, asset), defPath + "/" + asset)) {
          continue;
        }

        final File schemeDir = new File(dir, asset);
        if (schemeDir.exists()) {
          schemeDir.delete();
        }

        ResourceUtils.copyFileFromAssets(defPath + "/" + asset, schemeDir.getAbsolutePath());
      }
    } catch (IOException e) {
      LOG.error("Failed to extract color schemes", e);
    }
  }

  private static boolean shouldExtractScheme(
      final BaseApplication app, final File dir, final String path) throws IOException {

    final var schemePropFile = new File(dir, "scheme.prop");
    if (!schemePropFile.exists()) {
      return true;
    }

    final var files = app.getAssets().list(path);
    if (Arrays.stream(files).noneMatch("scheme.prop"::equals)) {
      // no scheme.prop file
      return true;
    }

    try {
      final var props = new Properties();
      Reader reader = new InputStreamReader(app.getAssets().open(path + "/scheme.prop"));
      props.load(reader);
      reader.close();

      final var version = Integer.parseInt(props.getProperty("scheme.version", "0"));
      if (version == 0) {
        return true;
      }

      props.clear();

      reader = new FileReader(schemePropFile);
      props.load(reader);
      reader.close();

      final var fileVersion = Integer.parseInt(props.getProperty("scheme.version", "0"));
      if (fileVersion < 0) {
        return true;
      }

      return version > fileVersion;
    } catch (Throwable err) {
      LOG.error("Failed to read color scheme version for scheme '{}'", path, err);
      return false;
    }
  }

  private static void writeNoMediaFile() {
    final var noMedia = new File(BaseApplication.getBaseInstance().getProjectsDir(), ".nomedia");
    if (!noMedia.exists()) {
      try {
        if (!noMedia.createNewFile()) {
          LOG.error("Failed to create .nomedia file in projects directory");
        }
      } catch (IOException e) {
        LOG.error("Failed to create .nomedia file in projects directory");
      }
    }
  }

  private static void extractAndroidJar() {
    if (!Environment.ANDROID_JAR.exists()) {
      ResourceUtils.copyFileFromAssets(
          getCommonAsset("android.jar"), Environment.ANDROID_JAR.getAbsolutePath());
    }
  }

  private static void deleteIdeenv() {
    final var file = new File(Environment.BIN_DIR, "ideenv");
    if (file.exists() && !file.delete()) {
      LOG.warn("Unable to delete file: {}", file);
    }
  }

  @NonNull
  @Contract(pure = true)
  public static String getCommonAsset(String name) {
    return COMMON_ASSET_DATA_DIR + "/" + name;
  }

  private static void extractAapt2() {
    if (!Environment.AAPT2.exists()) {
      final var context = BaseApplication.getBaseInstance();
      final var nativeLibraryDir = context.getApplicationInfo().nativeLibraryDir;
      final var sourceAapt2 = new File(nativeLibraryDir, "libaapt2.so");
      if (sourceAapt2.exists() && sourceAapt2.isFile()) {
        FilesKt.copyTo(sourceAapt2, Environment.AAPT2, true, ConstantsKt.DEFAULT_BUFFER_SIZE);
      } else {
        LOG.error("{} file does not exist! This can be problematic.", sourceAapt2);
      }
    }

    if (!Environment.AAPT2.canExecute() && !Environment.AAPT2.setExecutable(true)) {
      LOG.error("Cannot set executable permissions to AAPT2 binary");
    }
  }

  private static void extractToolingApi() {
    if (Environment.TOOLING_API_JAR.exists()) {
      FileUtils.delete(Environment.TOOLING_API_JAR);
    }

    ResourceUtils.copyFileFromAssets(
        getCommonAsset("tooling-api-all.jar"), Environment.TOOLING_API_JAR.getAbsolutePath());
  }

  private static void extractLocalMavenRepo(@NonNull BaseApplication app) {
    final var repoDir = Environment.LOCAL_MAVEN_REPO;
    if (repoDir == null) {
      LOG.error("LOCAL_MAVEN_REPO is not initialized");
      return;
    }

    try {
      extractLocalMavenRepo(
          () -> app.getAssets().open(getCommonAsset(LOCAL_MAVEN_REPO_ARCHIVE)),
          repoDir,
          BuildInfo.VERSION_NAME);
    } catch (IOException e) {
      LOG.error("Failed to extract local Maven repository", e);
    }
  }

  @FunctionalInterface
  interface ArchiveInputStreamSupplier {
    InputStream open() throws IOException;
  }

  static void extractLocalMavenRepo(
      @NonNull ArchiveInputStreamSupplier archiveSupplier,
      @NonNull File repoDir,
      @NonNull String expectedVersion)
      throws IOException {
    final var versionFile = new File(repoDir, VERSION_STAMP_FILE);
    if (repoDir.isDirectory() && isVersionStampMatching(versionFile, expectedVersion)) {
      return;
    }

    final var parentDir = repoDir.getParentFile();
    if (parentDir != null && !parentDir.exists() && !parentDir.mkdirs()) {
      throw new IOException("Failed to create parent directory: " + parentDir);
    }

    final var stagingDir = new File(parentDir, repoDir.getName() + ".tmp");
    final var backupDir = new File(parentDir, repoDir.getName() + ".old");

    if (stagingDir.exists()) {
      FilesKt.deleteRecursively(stagingDir);
    }
    if (!stagingDir.mkdirs()) {
      throw new IOException("Failed to create staging directory: " + stagingDir);
    }

    try {
      try (var rawIn = archiveSupplier.open();
          var zis = new ZipInputStream(new BufferedInputStream(rawIn))) {
        unzipToDirectory(zis, stagingDir);
      }

      FilesKt.writeText(
          new File(stagingDir, VERSION_STAMP_FILE), expectedVersion, StandardCharsets.UTF_8);

      if (backupDir.exists()) {
        FilesKt.deleteRecursively(backupDir);
      }

      final boolean hadExistingRepo = repoDir.exists();
      if (hadExistingRepo && !repoDir.renameTo(backupDir)) {
        FilesKt.deleteRecursively(repoDir);
      }

      if (!stagingDir.renameTo(repoDir)) {
        if (backupDir.exists()) {
          backupDir.renameTo(repoDir);
        }
        throw new IOException(
            "Failed to move staged Maven repository from " + stagingDir + " to " + repoDir);
      }

      if (backupDir.exists()) {
        FilesKt.deleteRecursively(backupDir);
      }
    } catch (Throwable err) {
      if (stagingDir.exists()) {
        FilesKt.deleteRecursively(stagingDir);
      }
      if (err instanceof IOException) {
        throw (IOException) err;
      }
      throw new IOException("Failed to extract local Maven repository", err);
    }
  }

  private static void unzipToDirectory(@NonNull ZipInputStream zis, @NonNull File targetDir)
      throws IOException {
    final var targetCanonicalPath = targetDir.getCanonicalPath() + File.separator;
    final var buffer = new byte[ConstantsKt.DEFAULT_BUFFER_SIZE];
    ZipEntry entry;
    while ((entry = zis.getNextEntry()) != null) {
      final var destFile = new File(targetDir, entry.getName());
      final var destCanonicalPath = destFile.getCanonicalPath();
      if (!destCanonicalPath.startsWith(targetCanonicalPath)) {
        throw new IOException("Zip entry is outside of target directory: " + entry.getName());
      }

      if (entry.isDirectory()) {
        if (!destFile.exists() && !destFile.mkdirs()) {
          throw new IOException("Failed to create directory: " + destFile);
        }
      } else {
        final var parent = destFile.getParentFile();
        if (parent != null && !parent.exists() && !parent.mkdirs()) {
          throw new IOException("Failed to create directory: " + parent);
        }

        try (var out = new BufferedOutputStream(new FileOutputStream(destFile))) {
          int count;
          while ((count = zis.read(buffer)) != -1) {
            out.write(buffer, 0, count);
          }
        }
      }
      zis.closeEntry();
    }
  }

  private static void writeInitScript() {
    writeInitScript(Environment.INIT_SCRIPT, readInitScript(), BuildInfo.VERSION_NAME);
  }

  static void writeInitScript(
      @NonNull File initScript, @NonNull String contents, @NonNull String expectedVersion) {
    final var parentDir = initScript.getParentFile();
    if (parentDir != null && !parentDir.exists()) {
      parentDir.mkdirs();
    }

    final var initScriptBak = new File(parentDir, initScript.getName() + ".bak");
    final var versionFile = new File(parentDir, INIT_SCRIPT_VERSION_FILE);

    FilesKt.writeText(initScriptBak, contents, StandardCharsets.UTF_8);
    if (!initScript.exists() || !isVersionStampMatching(versionFile, expectedVersion)) {
      FilesKt.writeText(initScript, contents, StandardCharsets.UTF_8);
      FilesKt.writeText(versionFile, expectedVersion, StandardCharsets.UTF_8);
    }
  }

  private static boolean isVersionStampMatching(
      @NonNull File versionFile, @NonNull String expectedVersion) {
    if (!versionFile.isFile()) {
      return false;
    }
    try {
      return expectedVersion.equals(FilesKt.readText(versionFile, StandardCharsets.UTF_8).trim());
    } catch (Throwable err) {
      LOG.warn("Failed to read version stamp file: {}", versionFile, err);
      return false;
    }
  }

  @NonNull
  private static String readInitScript() {
    return ResourceUtils.readAssets2String(getCommonAsset("androidide.init.gradle"));
  }
}
