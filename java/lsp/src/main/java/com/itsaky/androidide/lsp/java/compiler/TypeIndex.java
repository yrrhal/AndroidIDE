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
import com.itsaky.androidide.lsp.models.CompletionItem;
import com.itsaky.androidide.lsp.models.MatchLevel;
import com.itsaky.androidide.utils.SourceClassTrie;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Thread-safe, version-tracked type index for fast O(1) simple-name lookups and bounded top-K
 * completion candidate selection.
 *
 * <p>Immutable classpath and boot-classpath types are indexed once into a shared {@link IndexSlice}
 * (reused across {@link JavaCompilerService#copy()}). Mutable project source types from {@link
 * SourceClassTrie} are indexed into a separate lightweight overlay refreshed only when {@link
 * SourceClassTrie#getVersion()} changes.
 */
final class TypeIndex {

  private static final int CANCEL_CHECK_INTERVAL = 64;

  private final IndexSlice baseSlice;
  @Nullable private final SourceClassTrie sourceTrie;
  private final Object sourceLock = new Object();
  private final AtomicInteger baseBuildCount;
  private final AtomicInteger sourceRefreshCount = new AtomicInteger(0);
  private volatile SourceSnapshot sourceSnapshot;

  TypeIndex(
      @NonNull Set<String> classPathClasses,
      @NonNull Set<String> bootClasspathClasses,
      @Nullable SourceClassTrie sourceTrie) {
    this(
        IndexSlice.fromCollections(classPathClasses, bootClasspathClasses),
        sourceTrie,
        new AtomicInteger(1));
  }

  private TypeIndex(
      @NonNull IndexSlice baseSlice,
      @Nullable SourceClassTrie sourceTrie,
      @NonNull AtomicInteger baseBuildCount) {
    this.baseSlice = baseSlice;
    this.sourceTrie = sourceTrie;
    this.baseBuildCount = baseBuildCount;
    if (sourceTrie == null) {
      this.sourceSnapshot = SourceSnapshot.EMPTY;
    } else {
      this.sourceSnapshot = buildSourceSnapshot(sourceTrie);
    }
  }

  /**
   * Creates a lightweight view sharing the immutable classpath/boot-classpath base index.
   */
  @NonNull
  TypeIndex shareBase(@Nullable SourceClassTrie sourceTrie) {
    return new TypeIndex(this.baseSlice, sourceTrie, this.baseBuildCount);
  }

  int getBaseIndexBuildCount() {
    return baseBuildCount.get();
  }

  int getSourceIndexRefreshCount() {
    return sourceRefreshCount.get();
  }

  @NonNull
  private IndexSlice getSourceSlice() {
    final SourceClassTrie trie = this.sourceTrie;
    if (trie == null) {
      return IndexSlice.EMPTY;
    }

    final long currentVersion = trie.getVersion();
    SourceSnapshot snapshot = this.sourceSnapshot;
    if (snapshot != null && snapshot.version == currentVersion) {
      return snapshot.slice;
    }

    synchronized (sourceLock) {
      final long lockedVersion = trie.getVersion();
      snapshot = this.sourceSnapshot;
      if (snapshot != null && snapshot.version == lockedVersion) {
        return snapshot.slice;
      }
      snapshot = buildSourceSnapshot(trie);
      this.sourceSnapshot = snapshot;
      return snapshot.slice;
    }
  }

  @NonNull
  private SourceSnapshot buildSourceSnapshot(@NonNull SourceClassTrie trie) {
    // Capture version before reading allSources() so a concurrent mutation during traversal
    // causes the next query to see a newer version and refresh again.
    final long version = trie.getVersion();
    final List<SourceClassTrie.SourceNode> sources = trie.allSources();
    final List<String> names = new ArrayList<>(sources.size());
    for (int i = 0; i < sources.size(); i++) {
      names.add(sources.get(i).getQualifiedName());
    }
    sourceRefreshCount.incrementAndGet();
    return new SourceSnapshot(version, IndexSlice.fromCollections(names, Collections.emptyList()));
  }

  @NonNull
  TreeSet<String> publicTopLevelTypes() {
    final IndexSlice src = getSourceSlice();
    final TreeSet<String> all = new TreeSet<>();
    for (SimpleNameEntry entry : baseSlice.entriesByName) {
      all.addAll(entry.fqns);
    }
    for (SimpleNameEntry entry : src.entriesByName) {
      all.addAll(entry.fqns);
    }
    return all;
  }

  /**
   * Non-blocking existence check suitable for UI-thread menu preparation.
   *
   * <p>Checks the pre-indexed immutable classpath/boot-classpath base index first, then the cached
   * source snapshot if it is up to date. If the source trie has changed since the last refresh,
   * returns {@code true} without triggering a re-index on the calling thread so the action can
   * resolve candidates asynchronously during execution.
   */
  boolean hasQualifiedNameNonBlocking(@Nullable String simpleName) {
    if (simpleName == null || simpleName.isEmpty()) {
      return false;
    }

    if (simpleName.indexOf('.') >= 0) {
      final String tail = simpleName.substring(simpleName.lastIndexOf('.') + 1);
      final String suffix = "." + simpleName;
      if (sliceHasSuffix(baseSlice, tail, suffix)) {
        return true;
      }
      final SourceClassTrie trie = this.sourceTrie;
      if (trie == null) {
        return false;
      }
      final SourceSnapshot snapshot = this.sourceSnapshot;
      if (snapshot == null || snapshot.version != trie.getVersion()) {
        return true;
      }
      return sliceHasSuffix(snapshot.slice, tail, suffix);
    }

    final SimpleNameEntry baseEntry = baseSlice.bySimpleName.get(simpleName);
    if (baseEntry != null && baseEntry.hasQualified) {
      return true;
    }

    final SourceClassTrie trie = this.sourceTrie;
    if (trie == null) {
      return false;
    }

    final SourceSnapshot snapshot = this.sourceSnapshot;
    if (snapshot == null || snapshot.version != trie.getVersion()) {
      return true;
    }

    final SimpleNameEntry srcEntry = snapshot.slice.bySimpleName.get(simpleName);
    return srcEntry != null && srcEntry.hasQualified;
  }

  private static boolean sliceHasSuffix(
      @NonNull IndexSlice slice, @NonNull String tail, @NonNull String suffix) {
    final SimpleNameEntry entry = slice.bySimpleName.get(tail);
    if (entry == null) {
      return false;
    }
    for (int i = 0; i < entry.fqns.size(); i++) {
      if (entry.fqns.get(i).endsWith(suffix)) {
        return true;
      }
    }
    return false;
  }

  @NonNull
  List<String> findQualifiedNames(@Nullable String simpleName, boolean onlyOne) {
    if (simpleName == null || simpleName.isEmpty()) {
      return Collections.emptyList();
    }

    final IndexSlice src = getSourceSlice();

    if (simpleName.indexOf('.') >= 0) {
      final String tail = simpleName.substring(simpleName.lastIndexOf('.') + 1);
      final String suffix = "." + simpleName;
      return mergeQualifiedNames(
          baseSlice.bySimpleName.get(tail), src.bySimpleName.get(tail), suffix, onlyOne);
    }

    final SimpleNameEntry baseEntry = baseSlice.bySimpleName.get(simpleName);
    final SimpleNameEntry srcEntry = src.bySimpleName.get(simpleName);

    if (baseEntry == null && srcEntry == null) {
      return Collections.emptyList();
    }

    final int minLen = simpleName.length() + 1;
    if (srcEntry == null) {
      return extractQualified(baseEntry, minLen, onlyOne);
    }
    if (baseEntry == null) {
      return extractQualified(srcEntry, minLen, onlyOne);
    }

    final List<String> a = baseEntry.fqns;
    final List<String> b = srcEntry.fqns;
    final List<String> out = new ArrayList<>(onlyOne ? 1 : a.size() + b.size());
    int i = 0;
    int j = 0;
    while (i < a.size() || j < b.size()) {
      final String next;
      if (i >= a.size()) {
        next = b.get(j++);
      } else if (j >= b.size()) {
        next = a.get(i++);
      } else {
        final String fa = a.get(i);
        final String fb = b.get(j);
        final int cmp = fa.compareTo(fb);
        if (cmp < 0) {
          next = fa;
          i++;
        } else if (cmp > 0) {
          next = fb;
          j++;
        } else {
          next = fa;
          i++;
          j++;
        }
      }
      if (next.length() >= minLen) {
        out.add(next);
        if (onlyOne) {
          return out;
        }
      }
    }
    return out;
  }

  @NonNull
  private static List<String> extractQualified(
      @NonNull SimpleNameEntry entry, int minLen, boolean onlyOne) {
    if (!entry.hasQualified) {
      return Collections.emptyList();
    }
    final List<String> fqns = entry.fqns;
    if (onlyOne) {
      for (int i = 0; i < fqns.size(); i++) {
        final String fqn = fqns.get(i);
        if (fqn.length() >= minLen) {
          return Collections.singletonList(fqn);
        }
      }
      return Collections.emptyList();
    }
    if (entry.allQualified) {
      return new ArrayList<>(fqns);
    }
    final List<String> out = new ArrayList<>(fqns.size());
    for (int i = 0; i < fqns.size(); i++) {
      final String fqn = fqns.get(i);
      if (fqn.length() >= minLen) {
        out.add(fqn);
      }
    }
    return out;
  }

  @NonNull
  private static List<String> mergeQualifiedNames(
      @Nullable SimpleNameEntry baseEntry,
      @Nullable SimpleNameEntry srcEntry,
      @NonNull String suffix,
      boolean onlyOne) {
    final List<String> a = baseEntry != null ? baseEntry.fqns : Collections.emptyList();
    final List<String> b = srcEntry != null ? srcEntry.fqns : Collections.emptyList();
    if (a.isEmpty() && b.isEmpty()) {
      return Collections.emptyList();
    }
    final List<String> out = new ArrayList<>(onlyOne ? 1 : a.size() + b.size());
    int i = 0;
    int j = 0;
    while (i < a.size() || j < b.size()) {
      final String next;
      if (i >= a.size()) {
        next = b.get(j++);
      } else if (j >= b.size()) {
        next = a.get(i++);
      } else {
        final String fa = a.get(i);
        final String fb = b.get(j);
        final int cmp = fa.compareTo(fb);
        if (cmp < 0) {
          next = fa;
          i++;
        } else if (cmp > 0) {
          next = fb;
          j++;
        } else {
          next = fa;
          i++;
          j++;
        }
      }
      if (next.endsWith(suffix)) {
        out.add(next);
        if (onlyOne) {
          return out;
        }
      }
    }
    return out;
  }

  /**
   * Collects at most {@code maxItems} public top-level type candidates in exact {@code
   * CompletionItemComparator} order: {@code MatchLevel.ordinal()}, then {@code simpleName}
   * (case-sensitive), then fully-qualified name (matching stable sort over {@link TreeSet}).
   */
  @NonNull
  List<CompilerProvider.TypeCandidate> findTopCompletionTypes(
      @NonNull String partial,
      int maxItems,
      @Nullable Set<String> excludedFqns,
      @Nullable Runnable cancelCheck) {
    if (maxItems <= 0) {
      return Collections.emptyList();
    }

    final IndexSlice src = getSourceSlice();
    final List<CompilerProvider.TypeCandidate> result = new ArrayList<>(Math.min(maxItems, 64));

    if (partial.isEmpty()) {
      collectEmptyPrefix(baseSlice.entriesByName, src.entriesByName, maxItems, excludedFqns, result);
      return result;
    }

    // Level 0: CASE_SENSITIVE_EQUAL
    emitMergedFqns(
        baseSlice.bySimpleName.get(partial),
        src.bySimpleName.get(partial),
        MatchLevel.CASE_SENSITIVE_EQUAL,
        maxItems,
        excludedFqns,
        result);
    if (result.size() >= maxItems) {
      return result;
    }

    final String lowerPartial = partial.toLowerCase(Locale.ROOT);

    // Level 1: CASE_INSENSITIVE_EQUAL
    collectCaseInsensitiveEqual(
        baseSlice.byLowerSimpleName.get(lowerPartial),
        src.byLowerSimpleName.get(lowerPartial),
        partial,
        maxItems,
        excludedFqns,
        result);
    if (result.size() >= maxItems) {
      return result;
    }

    // Level 2: CASE_SENSITIVE_PREFIX
    collectCaseSensitivePrefix(
        baseSlice.entriesByName,
        src.entriesByName,
        partial,
        maxItems,
        excludedFqns,
        result);
    if (result.size() >= maxItems) {
      return result;
    }

    // Level 3: CASE_INSENSITIVE_PREFIX
    collectCaseInsensitivePrefix(
        baseSlice,
        src,
        partial,
        lowerPartial,
        maxItems,
        excludedFqns,
        cancelCheck,
        result);
    if (result.size() >= maxItems) {
      return result;
    }

    // Level 4: PARTIAL_MATCH
    collectPartialMatches(
        baseSlice.entriesByName,
        src.entriesByName,
        partial,
        lowerPartial,
        maxItems,
        excludedFqns,
        cancelCheck,
        result);

    return result;
  }

  private static void collectEmptyPrefix(
      @NonNull SimpleNameEntry[] baseEntries,
      @NonNull SimpleNameEntry[] srcEntries,
      int maxItems,
      @Nullable Set<String> excludedFqns,
      @NonNull List<CompilerProvider.TypeCandidate> out) {
    int bi = 0;
    int si = 0;
    while ((bi < baseEntries.length || si < srcEntries.length) && out.size() < maxItems) {
      final SimpleNameEntry b = bi < baseEntries.length ? baseEntries[bi] : null;
      final SimpleNameEntry s = si < srcEntries.length ? srcEntries[si] : null;
      final int cmp;
      if (b == null) {
        cmp = 1;
      } else if (s == null) {
        cmp = -1;
      } else {
        cmp = b.simpleName.compareTo(s.simpleName);
      }

      if (cmp < 0) {
        final MatchLevel level =
            b.simpleName.isEmpty()
                ? MatchLevel.CASE_SENSITIVE_EQUAL
                : MatchLevel.CASE_SENSITIVE_PREFIX;
        emitMergedFqns(b, null, level, maxItems, excludedFqns, out);
        bi++;
      } else if (cmp > 0) {
        final MatchLevel level =
            s.simpleName.isEmpty()
                ? MatchLevel.CASE_SENSITIVE_EQUAL
                : MatchLevel.CASE_SENSITIVE_PREFIX;
        emitMergedFqns(null, s, level, maxItems, excludedFqns, out);
        si++;
      } else {
        final MatchLevel level =
            b.simpleName.isEmpty()
                ? MatchLevel.CASE_SENSITIVE_EQUAL
                : MatchLevel.CASE_SENSITIVE_PREFIX;
        emitMergedFqns(b, s, level, maxItems, excludedFqns, out);
        bi++;
        si++;
      }
    }
  }

  private static void collectCaseInsensitiveEqual(
      @Nullable List<SimpleNameEntry> baseList,
      @Nullable List<SimpleNameEntry> srcList,
      @NonNull String partial,
      int maxItems,
      @Nullable Set<String> excludedFqns,
      @NonNull List<CompilerProvider.TypeCandidate> out) {
    final int bSize = baseList != null ? baseList.size() : 0;
    final int sSize = srcList != null ? srcList.size() : 0;
    int bi = 0;
    int si = 0;
    while ((bi < bSize || si < sSize) && out.size() < maxItems) {
      final SimpleNameEntry b = bi < bSize ? baseList.get(bi) : null;
      final SimpleNameEntry s = si < sSize ? srcList.get(si) : null;
      final int cmp;
      if (b == null) {
        cmp = 1;
      } else if (s == null) {
        cmp = -1;
      } else {
        cmp = b.simpleName.compareTo(s.simpleName);
      }

      if (cmp < 0) {
        if (!b.simpleName.equals(partial)) {
          emitMergedFqns(b, null, MatchLevel.CASE_INSENSITIVE_EQUAL, maxItems, excludedFqns, out);
        }
        bi++;
      } else if (cmp > 0) {
        if (!s.simpleName.equals(partial)) {
          emitMergedFqns(null, s, MatchLevel.CASE_INSENSITIVE_EQUAL, maxItems, excludedFqns, out);
        }
        si++;
      } else {
        if (!b.simpleName.equals(partial)) {
          emitMergedFqns(b, s, MatchLevel.CASE_INSENSITIVE_EQUAL, maxItems, excludedFqns, out);
        }
        bi++;
        si++;
      }
    }
  }

  private static void collectCaseSensitivePrefix(
      @NonNull SimpleNameEntry[] baseEntries,
      @NonNull SimpleNameEntry[] srcEntries,
      @NonNull String partial,
      int maxItems,
      @Nullable Set<String> excludedFqns,
      @NonNull List<CompilerProvider.TypeCandidate> out) {
    int bi = lowerBoundByName(baseEntries, partial);
    int si = lowerBoundByName(srcEntries, partial);
    final int partialLen = partial.length();

    while (out.size() < maxItems) {
      final SimpleNameEntry b =
          (bi < baseEntries.length && baseEntries[bi].simpleName.startsWith(partial))
              ? baseEntries[bi]
              : null;
      final SimpleNameEntry s =
          (si < srcEntries.length && srcEntries[si].simpleName.startsWith(partial))
              ? srcEntries[si]
              : null;
      if (b == null && s == null) {
        break;
      }

      final int cmp;
      if (b == null) {
        cmp = 1;
      } else if (s == null) {
        cmp = -1;
      } else {
        cmp = b.simpleName.compareTo(s.simpleName);
      }

      if (cmp < 0) {
        if (b.simpleName.length() > partialLen) {
          emitMergedFqns(b, null, MatchLevel.CASE_SENSITIVE_PREFIX, maxItems, excludedFqns, out);
        }
        bi++;
      } else if (cmp > 0) {
        if (s.simpleName.length() > partialLen) {
          emitMergedFqns(null, s, MatchLevel.CASE_SENSITIVE_PREFIX, maxItems, excludedFqns, out);
        }
        si++;
      } else {
        if (b.simpleName.length() > partialLen) {
          emitMergedFqns(b, s, MatchLevel.CASE_SENSITIVE_PREFIX, maxItems, excludedFqns, out);
        }
        bi++;
        si++;
      }
    }
  }

  private static void collectCaseInsensitivePrefix(
      @NonNull IndexSlice baseSlice,
      @NonNull IndexSlice srcSlice,
      @NonNull String partial,
      @NonNull String lowerPartial,
      int maxItems,
      @Nullable Set<String> excludedFqns,
      @Nullable Runnable cancelCheck,
      @NonNull List<CompilerProvider.TypeCandidate> out) {
    final int remaining = maxItems - out.size();
    if (remaining <= 0) {
      return;
    }

    // Max-heap: worst (lexicographically largest) candidate at peek()
    final PriorityQueue<HeapCandidate> heap =
        new PriorityQueue<>(
            remaining + 1,
            (a, b) -> {
              int cmp = b.simpleName.compareTo(a.simpleName);
              return cmp != 0 ? cmp : b.fqn.compareTo(a.fqn);
            });

    final int lowerLen = lowerPartial.length();
    scanCaseInsensitivePrefixSlice(
        baseSlice.entriesByLowerName,
        null,
        partial,
        lowerPartial,
        lowerLen,
        remaining,
        excludedFqns,
        cancelCheck,
        heap);
    scanCaseInsensitivePrefixSlice(
        srcSlice.entriesByLowerName,
        baseSlice,
        partial,
        lowerPartial,
        lowerLen,
        remaining,
        excludedFqns,
        cancelCheck,
        heap);

    if (heap.isEmpty()) {
      return;
    }

    final HeapCandidate[] sorted = heap.toArray(new HeapCandidate[0]);
    Arrays.sort(
        sorted,
        (a, b) -> {
          int cmp = a.simpleName.compareTo(b.simpleName);
          return cmp != 0 ? cmp : a.fqn.compareTo(b.fqn);
        });
    for (int i = 0; i < sorted.length && out.size() < maxItems; i++) {
      out.add(new CompilerProvider.TypeCandidate(sorted[i].fqn, MatchLevel.CASE_INSENSITIVE_PREFIX));
    }
  }

  private static void scanCaseInsensitivePrefixSlice(
      @NonNull SimpleNameEntry[] entries,
      @Nullable IndexSlice dedupAgainst,
      @NonNull String partial,
      @NonNull String lowerPartial,
      int lowerLen,
      int remaining,
      @Nullable Set<String> excludedFqns,
      @Nullable Runnable cancelCheck,
      @NonNull PriorityQueue<HeapCandidate> heap) {
    int idx = lowerBoundByLowerName(entries, lowerPartial);
    int steps = 0;
    while (idx < entries.length) {
      if (cancelCheck != null && (++steps & (CANCEL_CHECK_INTERVAL - 1)) == 0) {
        cancelCheck.run();
      }
      final SimpleNameEntry entry = entries[idx++];
      if (!entry.lowerSimpleName.startsWith(lowerPartial)) {
        break;
      }
      if (entry.lowerSimpleName.length() == lowerLen || entry.simpleName.startsWith(partial)) {
        continue;
      }
      if (heap.size() == remaining && entry.simpleName.compareTo(heap.peek().simpleName) > 0) {
        continue;
      }
      final List<String> fqns = entry.fqns;
      for (int i = 0; i < fqns.size(); i++) {
        final String fqn = fqns.get(i);
        if (excludedFqns != null && excludedFqns.contains(fqn)) {
          continue;
        }
        if (dedupAgainst != null && dedupAgainst.containsFqn(entry.simpleName, fqn)) {
          continue;
        }
        if (heap.size() < remaining) {
          heap.offer(new HeapCandidate(entry.simpleName, fqn));
        } else {
          final HeapCandidate worst = heap.peek();
          int cmp = entry.simpleName.compareTo(worst.simpleName);
          if (cmp < 0 || (cmp == 0 && fqn.compareTo(worst.fqn) < 0)) {
            heap.poll();
            heap.offer(new HeapCandidate(entry.simpleName, fqn));
          } else if (cmp == 0) {
            // fqns within entry are sorted ascending, so remaining fqns in this entry are >= fqn
            break;
          }
        }
      }
    }
  }

  private static void collectPartialMatches(
      @NonNull SimpleNameEntry[] baseEntries,
      @NonNull SimpleNameEntry[] srcEntries,
      @NonNull String partial,
      @NonNull String lowerPartial,
      int maxItems,
      @Nullable Set<String> excludedFqns,
      @Nullable Runnable cancelCheck,
      @NonNull List<CompilerProvider.TypeCandidate> out) {
    int bi = 0;
    int si = 0;
    int steps = 0;
    while ((bi < baseEntries.length || si < srcEntries.length) && out.size() < maxItems) {
      if (cancelCheck != null && (++steps & (CANCEL_CHECK_INTERVAL - 1)) == 0) {
        cancelCheck.run();
      }
      final SimpleNameEntry b = bi < baseEntries.length ? baseEntries[bi] : null;
      final SimpleNameEntry s = si < srcEntries.length ? srcEntries[si] : null;
      final int cmp;
      if (b == null) {
        cmp = 1;
      } else if (s == null) {
        cmp = -1;
      } else {
        cmp = b.simpleName.compareTo(s.simpleName);
      }

      final SimpleNameEntry primary;
      final SimpleNameEntry baseCandidate;
      final SimpleNameEntry srcCandidate;
      if (cmp < 0) {
        primary = b;
        baseCandidate = b;
        srcCandidate = null;
        bi++;
      } else if (cmp > 0) {
        primary = s;
        baseCandidate = null;
        srcCandidate = s;
        si++;
      } else {
        primary = b;
        baseCandidate = b;
        srcCandidate = s;
        bi++;
        si++;
      }

      if (primary.lowerSimpleName.startsWith(lowerPartial)) {
        continue;
      }
      if (CompletionItem.matchLevel(primary.simpleName, partial) == MatchLevel.PARTIAL_MATCH) {
        emitMergedFqns(
            baseCandidate, srcCandidate, MatchLevel.PARTIAL_MATCH, maxItems, excludedFqns, out);
      }
    }
  }

  private static void emitMergedFqns(
      @Nullable SimpleNameEntry baseEntry,
      @Nullable SimpleNameEntry srcEntry,
      @NonNull MatchLevel level,
      int maxItems,
      @Nullable Set<String> excludedFqns,
      @NonNull List<CompilerProvider.TypeCandidate> out) {
    if (baseEntry == null && srcEntry == null) {
      return;
    }
    if (srcEntry == null) {
      final List<String> fqns = baseEntry.fqns;
      for (int i = 0; i < fqns.size() && out.size() < maxItems; i++) {
        final String fqn = fqns.get(i);
        if (excludedFqns == null || !excludedFqns.contains(fqn)) {
          out.add(new CompilerProvider.TypeCandidate(fqn, level));
        }
      }
      return;
    }
    if (baseEntry == null) {
      final List<String> fqns = srcEntry.fqns;
      for (int i = 0; i < fqns.size() && out.size() < maxItems; i++) {
        final String fqn = fqns.get(i);
        if (excludedFqns == null || !excludedFqns.contains(fqn)) {
          out.add(new CompilerProvider.TypeCandidate(fqn, level));
        }
      }
      return;
    }

    final List<String> a = baseEntry.fqns;
    final List<String> b = srcEntry.fqns;
    int i = 0;
    int j = 0;
    while ((i < a.size() || j < b.size()) && out.size() < maxItems) {
      final String next;
      if (i >= a.size()) {
        next = b.get(j++);
      } else if (j >= b.size()) {
        next = a.get(i++);
      } else {
        final String fa = a.get(i);
        final String fb = b.get(j);
        final int cmp = fa.compareTo(fb);
        if (cmp < 0) {
          next = fa;
          i++;
        } else if (cmp > 0) {
          next = fb;
          j++;
        } else {
          next = fa;
          i++;
          j++;
        }
      }
      if (excludedFqns == null || !excludedFqns.contains(next)) {
        out.add(new CompilerProvider.TypeCandidate(next, level));
      }
    }
  }

  private static int lowerBoundByName(@NonNull SimpleNameEntry[] entries, @NonNull String target) {
    int lo = 0;
    int hi = entries.length;
    while (lo < hi) {
      int mid = (lo + hi) >>> 1;
      if (entries[mid].simpleName.compareTo(target) < 0) {
        lo = mid + 1;
      } else {
        hi = mid;
      }
    }
    return lo;
  }

  private static int lowerBoundByLowerName(
      @NonNull SimpleNameEntry[] entries, @NonNull String lowerTarget) {
    int lo = 0;
    int hi = entries.length;
    while (lo < hi) {
      int mid = (lo + hi) >>> 1;
      if (entries[mid].lowerSimpleName.compareTo(lowerTarget) < 0) {
        lo = mid + 1;
      } else {
        hi = mid;
      }
    }
    return lo;
  }

  private static final class HeapCandidate {
    final String simpleName;
    final String fqn;

    HeapCandidate(String simpleName, String fqn) {
      this.simpleName = simpleName;
      this.fqn = fqn;
    }
  }

  private static final class SourceSnapshot {
    static final SourceSnapshot EMPTY = new SourceSnapshot(0L, IndexSlice.EMPTY);

    final long version;
    final IndexSlice slice;

    SourceSnapshot(long version, IndexSlice slice) {
      this.version = version;
      this.slice = slice;
    }
  }

  private static final class SimpleNameEntry {
    final String simpleName;
    final String lowerSimpleName;
    final List<String> fqns;
    final boolean hasQualified;
    final boolean allQualified;

    SimpleNameEntry(
        String simpleName,
        String lowerSimpleName,
        List<String> fqns,
        boolean hasQualified,
        boolean allQualified) {
      this.simpleName = simpleName;
      this.lowerSimpleName = lowerSimpleName;
      this.fqns = fqns;
      this.hasQualified = hasQualified;
      this.allQualified = allQualified;
    }
  }

  private static final class IndexSlice {
    static final IndexSlice EMPTY =
        new IndexSlice(
            Collections.emptyMap(),
            Collections.emptyMap(),
            new SimpleNameEntry[0],
            new SimpleNameEntry[0]);

    private static final Comparator<SimpleNameEntry> BY_NAME =
        (a, b) -> a.simpleName.compareTo(b.simpleName);

    private static final Comparator<SimpleNameEntry> BY_LOWER_THEN_NAME =
        (a, b) -> {
          int cmp = a.lowerSimpleName.compareTo(b.lowerSimpleName);
          return cmp != 0 ? cmp : a.simpleName.compareTo(b.simpleName);
        };

    final Map<String, SimpleNameEntry> bySimpleName;
    final Map<String, List<SimpleNameEntry>> byLowerSimpleName;
    final SimpleNameEntry[] entriesByName;
    final SimpleNameEntry[] entriesByLowerName;

    private IndexSlice(
        Map<String, SimpleNameEntry> bySimpleName,
        Map<String, List<SimpleNameEntry>> byLowerSimpleName,
        SimpleNameEntry[] entriesByName,
        SimpleNameEntry[] entriesByLowerName) {
      this.bySimpleName = bySimpleName;
      this.byLowerSimpleName = byLowerSimpleName;
      this.entriesByName = entriesByName;
      this.entriesByLowerName = entriesByLowerName;
    }

    boolean containsFqn(@NonNull String simpleName, @NonNull String fqn) {
      final SimpleNameEntry entry = bySimpleName.get(simpleName);
      if (entry == null) {
        return false;
      }
      final List<String> fqns = entry.fqns;
      if (fqns.size() <= 4) {
        return fqns.contains(fqn);
      }
      return Collections.binarySearch(fqns, fqn) >= 0;
    }

    @NonNull
    static IndexSlice fromCollections(
        @NonNull Collection<String> first, @NonNull Collection<String> second) {
      final int estimatedSize = first.size() + second.size();
      if (estimatedSize == 0) {
        return EMPTY;
      }

      final Map<String, List<String>> grouped = new HashMap<>(Math.max(16, estimatedSize));
      addAllNormalized(first, grouped);
      addAllNormalized(second, grouped);

      if (grouped.isEmpty()) {
        return EMPTY;
      }

      final int uniqueCount = grouped.size();
      final Map<String, SimpleNameEntry> bySimple = new HashMap<>(uniqueCount * 2);
      final Map<String, List<SimpleNameEntry>> byLowerTemp = new HashMap<>(uniqueCount * 2);
      final SimpleNameEntry[] byName = new SimpleNameEntry[uniqueCount];

      int idx = 0;
      for (Map.Entry<String, List<String>> mapEntry : grouped.entrySet()) {
        final String simpleName = mapEntry.getKey();
        final List<String> rawList = mapEntry.getValue();
        final List<String> normalizedList;
        if (rawList.size() == 1) {
          normalizedList = Collections.singletonList(rawList.get(0));
        } else {
          Collections.sort(rawList);
          // Deduplicate sorted list in-place
          int write = 1;
          for (int read = 1; read < rawList.size(); read++) {
            if (!rawList.get(read).equals(rawList.get(write - 1))) {
              rawList.set(write++, rawList.get(read));
            }
          }
          if (write == 1) {
            normalizedList = Collections.singletonList(rawList.get(0));
          } else {
            normalizedList =
                Collections.unmodifiableList(
                    write == rawList.size() ? rawList : new ArrayList<>(rawList.subList(0, write)));
          }
        }

        final int minQualifiedLen = simpleName.length() + 1;
        boolean hasQualified = false;
        boolean allQualified = true;
        for (int i = 0; i < normalizedList.size(); i++) {
          if (normalizedList.get(i).length() >= minQualifiedLen) {
            hasQualified = true;
          } else {
            allQualified = false;
          }
        }

        final String lowerSimple = simpleName.toLowerCase(Locale.ROOT);
        final SimpleNameEntry entry =
            new SimpleNameEntry(simpleName, lowerSimple, normalizedList, hasQualified, allQualified);
        bySimple.put(simpleName, entry);
        byName[idx++] = entry;

        List<SimpleNameEntry> lowerBucket = byLowerTemp.get(lowerSimple);
        if (lowerBucket == null) {
          lowerBucket = new ArrayList<>(1);
          byLowerTemp.put(lowerSimple, lowerBucket);
        }
        lowerBucket.add(entry);
      }

      final Map<String, List<SimpleNameEntry>> byLower = new HashMap<>(byLowerTemp.size() * 2);
      for (Map.Entry<String, List<SimpleNameEntry>> lowerEntry : byLowerTemp.entrySet()) {
        final List<SimpleNameEntry> bucket = lowerEntry.getValue();
        if (bucket.size() == 1) {
          byLower.put(lowerEntry.getKey(), Collections.singletonList(bucket.get(0)));
        } else {
          bucket.sort(BY_NAME);
          byLower.put(lowerEntry.getKey(), Collections.unmodifiableList(bucket));
        }
      }

      Arrays.sort(byName, BY_NAME);
      final SimpleNameEntry[] byLowerArr = Arrays.copyOf(byName, byName.length);
      Arrays.sort(byLowerArr, BY_LOWER_THEN_NAME);

      return new IndexSlice(
          Collections.unmodifiableMap(bySimple),
          Collections.unmodifiableMap(byLower),
          byName,
          byLowerArr);
    }

    private static void addAllNormalized(
        @NonNull Collection<String> source, @NonNull Map<String, List<String>> grouped) {
      for (String raw : source) {
        if (raw == null || raw.isEmpty()) {
          continue;
        }
        final String fqn = raw.indexOf('/') >= 0 ? raw.replace('/', '.') : raw;
        final int lastDot = fqn.lastIndexOf('.');
        final String simpleName = lastDot >= 0 ? fqn.substring(lastDot + 1) : fqn;
        List<String> list = grouped.get(simpleName);
        if (list == null) {
          list = new ArrayList<>(1);
          grouped.put(simpleName, list);
        }
        list.add(fqn);
      }
    }
  }
}
