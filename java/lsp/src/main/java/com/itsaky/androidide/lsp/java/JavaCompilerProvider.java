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

package com.itsaky.androidide.lsp.java;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.VisibleForTesting;
import com.itsaky.androidide.lsp.java.compiler.JavaCompilerService;
import com.itsaky.androidide.lsp.java.compiler.SourceFileManager;
import com.itsaky.androidide.projects.ModuleProject;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Provides {@link JavaCompilerService} instances for different {@link ModuleProject}s.
 *
 * @author Akash Yadav
 */
public class JavaCompilerProvider {

  private static JavaCompilerProvider sInstance;
  private final Map<ModuleProject, JavaCompilerService> mCompilers = new ConcurrentHashMap<>();

  private JavaCompilerProvider() {}

  @NonNull
  public static JavaCompilerService get(ModuleProject module) {
    return JavaCompilerProvider.getInstance().forModule(module);
  }

  public static JavaCompilerProvider getInstance() {
    if (sInstance == null) {
      sInstance = new JavaCompilerProvider();
    }

    return sInstance;
  }

  @NonNull
  public synchronized JavaCompilerService forModule(ModuleProject module) {
    // A module instance is set to the compiler only in case the project is initialized or
    // this method was called with other mdoule instance.
    final JavaCompilerService cached = mCompilers.get(module);
    if (cached != null && cached.getModule() != null) {
      return cached;
    }

    final JavaCompilerService newInstance = new JavaCompilerService(module);
    mCompilers.put(module, newInstance);

    return newInstance;
  }

  @VisibleForTesting
  @Nullable
  public synchronized JavaCompilerService getCached(ModuleProject module) {
    return mCompilers.get(module);
  }

  public synchronized boolean destroy(
      @NonNull ModuleProject module, @NonNull JavaCompilerService expected) {
    if (mCompilers.remove(module, expected)) {
      expected.destroy();
      return true;
    }
    return false;
  }

  @NonNull
  public synchronized Set<ModuleProject> getBusyModules() {
    final Set<ModuleProject> busy = new HashSet<>();
    for (final Map.Entry<ModuleProject, JavaCompilerService> entry : mCompilers.entrySet()) {
      if (entry.getValue().getSynchronizedTask().isBusy()) {
        busy.add(entry.getKey());
      }
    }
    return busy;
  }

  public int destroyIdleCompilers() {
    final List<JavaCompilerService> idleCompilers = new ArrayList<>();
    final Set<ModuleProject> busyModules = new HashSet<>();
    synchronized (this) {
      for (final Map.Entry<ModuleProject, JavaCompilerService> entry :
          new ArrayList<>(mCompilers.entrySet())) {
        final JavaCompilerService compiler = entry.getValue();
        if (compiler.getSynchronizedTask().isBusy()) {
          busyModules.add(entry.getKey());
        } else {
          if (mCompilers.remove(entry.getKey(), compiler)) {
            idleCompilers.add(compiler);
          }
        }
      }
    }

    for (final JavaCompilerService compiler : idleCompilers) {
      compiler.destroy();
    }

    if (!JavaCompilerService.NO_MODULE_COMPILER.getSynchronizedTask().isBusy()) {
      JavaCompilerService.NO_MODULE_COMPILER.destroy();
    }

    SourceFileManager.clearCacheExcluding(busyModules);
    return idleCompilers.size();
  }

  // TODO This currently destroys all the compiler instances
  //  We must have a method to destroy only the required instance in
  //  JavaLanguageServer.handleFailure(LSPFailure)
  public synchronized void destroy() {
    for (final JavaCompilerService compiler : mCompilers.values()) {
      compiler.destroy();
    }
    mCompilers.clear();
  }
}
