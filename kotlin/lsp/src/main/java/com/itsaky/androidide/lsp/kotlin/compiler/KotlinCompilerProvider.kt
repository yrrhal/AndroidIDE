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

package com.itsaky.androidide.lsp.kotlin.compiler

import com.itsaky.androidide.projects.ModuleProject
import java.util.concurrent.ConcurrentHashMap

/** Provides and caches [KotlinCompilerService] instances per [ModuleProject]. */
class KotlinCompilerProvider private constructor() {

  private val compilers = ConcurrentHashMap<ModuleProject, KotlinCompilerService>()

  fun forModule(module: ModuleProject): KotlinCompilerService {
    return compilers.computeIfAbsent(module) { KotlinCompilerService(it) }
  }

  fun destroyForModule(module: ModuleProject) {
    compilers.remove(module)?.destroy()
  }

  fun destroyIdleCompilers(): Int {
    val idleCompilers = mutableListOf<KotlinCompilerService>()
    for ((module, compiler) in compilers.entries.toList()) {
      if (!compiler.isBusy() && compilers.remove(module, compiler)) {
        idleCompilers.add(compiler)
      }
    }
    idleCompilers.forEach { it.destroy() }
    if (!KotlinCompilerService.NO_MODULE_COMPILER.isBusy()) {
      KotlinCompilerService.NO_MODULE_COMPILER.destroy()
    }
    return idleCompilers.size
  }

  fun destroy() {
    val snapshot = compilers.values.toList()
    compilers.clear()
    snapshot.forEach { it.destroy() }
    KotlinCompilerService.NO_MODULE_COMPILER.destroy()
  }

  companion object {
    @Volatile private var instance: KotlinCompilerProvider? = null

    @JvmStatic
    fun getInstance(): KotlinCompilerProvider {
      return instance
        ?: synchronized(this) { instance ?: KotlinCompilerProvider().also { instance = it } }
    }

    @JvmStatic
    fun get(module: ModuleProject): KotlinCompilerService {
      return getInstance().forModule(module)
    }
  }
}
