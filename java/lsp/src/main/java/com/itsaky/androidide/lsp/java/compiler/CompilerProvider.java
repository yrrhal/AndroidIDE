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

package com.itsaky.androidide.lsp.java.compiler;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import com.itsaky.androidide.lsp.java.models.CompilationRequest;
import com.itsaky.androidide.lsp.java.parser.ParseTask;
import com.itsaky.androidide.lsp.models.CompletionItem;
import com.itsaky.androidide.lsp.models.MatchLevel;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;
import jdkx.tools.JavaFileObject;

public interface CompilerProvider {
  Path NOT_FOUND = Paths.get("");

  final class TypeCandidate {
    @NonNull public final String qualifiedName;
    @NonNull public final MatchLevel matchLevel;

    public TypeCandidate(@NonNull String qualifiedName, @NonNull MatchLevel matchLevel) {
      this.qualifiedName = qualifiedName;
      this.matchLevel = matchLevel;
    }
  }

  TreeSet<String> publicTopLevelTypes();

  TreeSet<String> packagePrivateTopLevelTypes(String packageName);

  Optional<JavaFileObject> findAnywhere(String className);

  Path findTypeDeclaration(String className);

  Path[] findTypeReferences(String className);

  Path[] findMemberReferences(String className, String memberName);

  default List<String> findQualifiedNames(String simpleName) {
    return findQualifiedNames(simpleName, false);
  }

  List<String> findQualifiedNames(String simpleName, boolean onlyOne);

  /**
   * Non-blocking check for whether any qualified type matches {@code simpleName}.
   *
   * <p>Implementations backed by a cached index should avoid triggering uncached rebuilds on the
   * calling thread (e.g. UI thread menu preparation).
   */
  default boolean hasCachedQualifiedName(String simpleName) {
    return !findQualifiedNames(simpleName, true).isEmpty();
  }

  /**
   * Returns at most {@code maxItems} public top-level type candidates matching {@code partial} in
   * completion ranking order without requiring callers to materialize a full {@link TreeSet}.
   */
  default List<TypeCandidate> findTopCompletionTypes(
      @NonNull String partial,
      int maxItems,
      @Nullable Set<String> excludedFqns,
      @Nullable Runnable cancelCheck) {
    if (maxItems <= 0) {
      return new ArrayList<>();
    }
    final List<TypeCandidate> matched = new ArrayList<>();
    for (String className : publicTopLevelTypes()) {
      if (cancelCheck != null) {
        cancelCheck.run();
      }
      if (excludedFqns != null && excludedFqns.contains(className)) {
        continue;
      }
      final int lastDot = className.lastIndexOf('.');
      final String simpleName = lastDot >= 0 ? className.substring(lastDot + 1) : className;
      final MatchLevel matchLevel = CompletionItem.matchLevel(simpleName, partial);
      if (matchLevel != MatchLevel.NO_MATCH) {
        matched.add(new TypeCandidate(className, matchLevel));
      }
    }
    matched.sort(
        Comparator.comparingInt((TypeCandidate c) -> c.matchLevel.ordinal())
            .thenComparing(
                c -> {
                  int dot = c.qualifiedName.lastIndexOf('.');
                  return dot >= 0 ? c.qualifiedName.substring(dot + 1) : c.qualifiedName;
                }));
    return matched.size() > maxItems ? new ArrayList<>(matched.subList(0, maxItems)) : matched;
  }

  ParseTask parse(Path file);

  ParseTask parse(JavaFileObject file);

  default SynchronizedTask compile(Path... files) {
    return compile(Arrays.stream(files).map(SourceFileObject::new).collect(Collectors.toList()));
  }

  default SynchronizedTask compile(Collection<? extends JavaFileObject> sources) {
    return compile(new CompilationRequest(sources));
  }

  SynchronizedTask compile(CompilationRequest request);
}
