/************************************************************************************
 * This file is part of AndroidIDE.
 *
 *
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
package com.itsaky.androidide.utils;

import com.blankj.utilcode.util.FileIOUtils;
import com.blankj.utilcode.util.FileUtils;
import com.itsaky.androidide.models.Position;
import com.itsaky.androidide.models.Range;
import com.itsaky.androidide.models.SearchResult;
import com.itsaky.androidide.tasks.TaskExecutor;
import io.github.rosemoe.sora.text.CharPosition;
import io.github.rosemoe.sora.text.Content;
import java.io.File;
import java.io.FileFilter;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/**
 * This class provides API to search in files recursively
 *
 * @author Akash Yadav
 */
public class RecursiveFileSearcher {

  public static final Set<String> DEFAULT_EXCLUDED_DIRS =
      Collections.unmodifiableSet(new HashSet<>(Arrays.asList(".git", ".gradle", "build", ".idea")));

  /**
   * Options controlling recursive project search behavior.
   */
  public static class SearchOptions {

    public final boolean matchCase;
    public final boolean useRegex;
    public final Set<String> excludedDirs;
    public final boolean respectGitIgnore;
    public final Map<File, String> openFileContents;
    public final String replacement;

    public SearchOptions() {
      this(true, false, DEFAULT_EXCLUDED_DIRS, true, Collections.emptyMap(), null);
    }

    public SearchOptions(
        boolean matchCase,
        boolean useRegex,
        Set<String> excludedDirs,
        boolean respectGitIgnore,
        Map<File, String> openFileContents,
        String replacement) {
      this.matchCase = matchCase;
      this.useRegex = useRegex;
      this.excludedDirs =
          excludedDirs == null
              ? DEFAULT_EXCLUDED_DIRS
              : Collections.unmodifiableSet(new HashSet<>(excludedDirs));
      this.respectGitIgnore = respectGitIgnore;
      this.openFileContents = canonicalizeOpenFiles(openFileContents);
      this.replacement = replacement;
    }

    private static Map<File, String> canonicalizeOpenFiles(Map<File, String> source) {
      if (source == null || source.isEmpty()) {
        return Collections.emptyMap();
      }
      final Map<File, String> map = new HashMap<>(source.size());
      for (Map.Entry<File, String> entry : source.entrySet()) {
        if (entry.getKey() != null && entry.getValue() != null) {
          map.put(canonicalOrSelf(entry.getKey()), entry.getValue());
        }
      }
      return Collections.unmodifiableMap(map);
    }
  }

  /**
   * Compiles the search query into a regex {@link Pattern} according to the given flags.
   *
   * @throws PatternSyntaxException if {@code useRegex} is {@code true} and {@code query} is invalid
   */
  public static Pattern compilePattern(String query, boolean matchCase, boolean useRegex)
      throws PatternSyntaxException {
    int flags = matchCase ? 0 : (Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    String patternText = useRegex ? query : Pattern.quote(query);
    return Pattern.compile(patternText, flags);
  }

  /**
   * Search the given text in files recursively in given search directories
   *
   * @param text Text to search
   * @param exts Extensions of file to search. Maybe null.
   * @param searchDirs Directories to search in. Subdirectories will be included
   * @param callback A listener that will listen to the search result
   */
  public static void searchRecursiveAsync(
      String text, List<String> exts, List<File> searchDirs, Callback callback) {
    searchRecursiveAsync(text, exts, searchDirs, new SearchOptions(), callback, null);
  }

  /**
   * Search the given text in files recursively with configurable {@link SearchOptions}.
   */
  public static void searchRecursiveAsync(
      String text,
      List<String> exts,
      List<File> searchDirs,
      SearchOptions options,
      Callback callback,
      ErrorCallback errorCallback) {
    // Cannot search empty or null text
    if (text == null || text.isEmpty()) {
      return;
    }

    // If there is no listener to the search, search is meaningless
    if (callback == null) {
      return;
    }

    // Avoid searching if no directories are specified
    if (searchDirs == null || searchDirs.isEmpty()) {
      return;
    }

    final SearchOptions effectiveOptions = options == null ? new SearchOptions() : options;
    final Pattern compiled;
    try {
      compiled = compilePattern(text, effectiveOptions.matchCase, effectiveOptions.useRegex);
    } catch (PatternSyntaxException e) {
      if (errorCallback != null) {
        errorCallback.onError(e);
      }
      return;
    }

    TaskExecutor.executeAsyncProvideError(
        new Searcher(compiled, exts, searchDirs, effectiveOptions),
        (results, error) -> {
          if (error != null) {
            if (errorCallback != null) {
              errorCallback.onError(error);
            }
          } else {
            callback.onResult(results != null ? results : Collections.emptyMap());
          }
        });
  }

  /**
   * Synchronous search entry point for direct execution and unit testing.
   */
  public static Map<File, List<SearchResult>> search(
      String text, List<String> exts, List<File> searchDirs, SearchOptions options)
      throws Exception {
    if (text == null || text.isEmpty() || searchDirs == null || searchDirs.isEmpty()) {
      return Collections.emptyMap();
    }
    final SearchOptions effectiveOptions = options == null ? new SearchOptions() : options;
    final Pattern compiled =
        compilePattern(text, effectiveOptions.matchCase, effectiveOptions.useRegex);
    return new Searcher(compiled, exts, searchDirs, effectiveOptions).call();
  }

  private static File canonicalOrSelf(File file) {
    try {
      return file.getCanonicalFile();
    } catch (IOException e) {
      return file.getAbsoluteFile();
    }
  }

  private static class Searcher implements Callable<Map<File, List<SearchResult>>> {

    private final Pattern pattern;
    private final List<String> exts;
    private final List<File> dirs;
    private final SearchOptions options;

    public Searcher(
        Pattern pattern, List<String> exts, List<File> dirs, SearchOptions options) {
      this.pattern = pattern;
      this.exts = exts;
      this.dirs = dirs;
      this.options = options;
    }

    @Override
    public Map<File, List<SearchResult>> call() throws Exception {
      final Map<File, List<SearchResult>> result = new LinkedHashMap<>();
      final Set<File> visitedFiles = new HashSet<>();
      final MultiFileFilter filter = new MultiFileFilter(exts);

      for (int i = 0; i < dirs.size(); i++) {
        final File dir = dirs.get(i);
        if (dir == null || !dir.exists()) {
          continue;
        }
        final File canonicalDir = canonicalOrSelf(dir);
        final GitIgnoreMatcher gitIgnore =
            options.respectGitIgnore ? GitIgnoreMatcher.fromDirectory(canonicalDir) : null;

        final List<File> files = new ArrayList<>();
        collectFiles(canonicalDir, filter, gitIgnore, visitedFiles, files);

        for (int j = 0; j < files.size(); j++) {
          final File file = files.get(j);
          final String openText = options.openFileContents.get(file);
          final String text = openText != null ? openText : FileIOUtils.readFile2String(file);
          if (text == null || text.trim().isEmpty()) {
            continue;
          }
          final List<SearchResult> ranges = findMatchesInText(file, text);
          if (!ranges.isEmpty()) {
            result.put(file, ranges);
          }
        }
      }
      return result;
    }

    private void collectFiles(
        File dir,
        MultiFileFilter filter,
        GitIgnoreMatcher gitIgnore,
        Set<File> visitedFiles,
        List<File> outFiles) {
      if (dir.isFile()) {
        final File canonical = canonicalOrSelf(dir);
        if (visitedFiles.add(canonical) && shouldIncludeFile(canonical, filter, gitIgnore)) {
          outFiles.add(canonical);
        }
        return;
      }

      final File[] children = dir.listFiles();
      if (children == null || children.length == 0) {
        return;
      }

      Arrays.sort(children, (a, b) -> a.getName().compareToIgnoreCase(b.getName()));

      for (File child : children) {
        final String name = child.getName();
        if (child.isDirectory()) {
          // Prune excluded directories BEFORE descending
          if (options.excludedDirs.contains(name)) {
            continue;
          }
          if (gitIgnore != null && gitIgnore.isIgnored(child, true)) {
            continue;
          }
          final GitIgnoreMatcher childGitIgnore =
              gitIgnore != null ? gitIgnore.forSubdirectory(child) : null;
          collectFiles(child, filter, childGitIgnore, visitedFiles, outFiles);
        } else if (child.isFile()) {
          final File canonical = canonicalOrSelf(child);
          if (visitedFiles.add(canonical) && shouldIncludeFile(canonical, filter, gitIgnore)) {
            outFiles.add(canonical);
          }
        }
      }
    }

    private boolean shouldIncludeFile(
        File canonicalFile, MultiFileFilter filter, GitIgnoreMatcher gitIgnore) {
      if (gitIgnore != null && gitIgnore.isIgnored(canonicalFile, false)) {
        return false;
      }
      if (options.openFileContents.containsKey(canonicalFile)) {
        return filter.acceptExtension(canonicalFile);
      }
      return filter.accept(canonicalFile);
    }

    private List<SearchResult> findMatchesInText(File file, String text) {
      final Content content = new Content(text);
      final List<SearchResult> ranges = new ArrayList<>();
      final Matcher matcher = pattern.matcher(text);
      final boolean computeReplacement = options.replacement != null;
      final String literalReplacement =
          computeReplacement && !options.useRegex
              ? Matcher.quoteReplacement(options.replacement)
              : options.replacement;

      int lastAppendPos = 0;
      while (matcher.find()) {
        final int startOffset = matcher.start();
        final int endOffset = matcher.end();
        final Range range = new Range();
        final CharPosition start = content.getIndexer().getCharPosition(startOffset);
        final CharPosition end = content.getIndexer().getCharPosition(endOffset);
        range.setStart(new Position(start.line, start.column));
        range.setEnd(new Position(end.line, end.column));

        final int snippetStart = Math.max(0, startOffset - 30);
        final int snippetEnd = Math.min(endOffset + 31, text.length());
        final String rawSnippet = text.substring(snippetStart, snippetEnd);
        final String sub = "...".concat(rawSnippet).trim().concat("...").replaceAll("\\s+", " ");
        final String match = text.substring(startOffset, endOffset);

        String resolvedReplacement = null;
        String previewLine = null;
        if (computeReplacement) {
          resolvedReplacement =
              computeSingleReplacement(matcher, literalReplacement, startOffset, lastAppendPos);
          lastAppendPos = endOffset;

          final String prefix = text.substring(snippetStart, startOffset);
          final String suffix = text.substring(endOffset, snippetEnd);
          previewLine =
              "..."
                  .concat(prefix + resolvedReplacement + suffix)
                  .trim()
                  .concat("...")
                  .replaceAll("\\s+", " ");
        }

        ranges.add(
            new SearchResult(
                range, file, sub, match, startOffset, endOffset, resolvedReplacement, previewLine));
      }
      return ranges;
    }

    private String computeSingleReplacement(
        Matcher matcher, String replacementSpec, int startOffset, int lastAppendPos) {
      if (!options.useRegex) {
        return options.replacement;
      }
      final StringBuffer sb = new StringBuffer();
      matcher.appendReplacement(sb, replacementSpec);
      final int prefixLength = Math.max(0, startOffset - lastAppendPos);
      if (prefixLength <= sb.length()) {
        return sb.substring(prefixLength);
      }
      return sb.toString();
    }
  }

  private static class MultiFileFilter implements FileFilter {

    private final List<String> exts;

    public MultiFileFilter(List<String> exts) {
      this.exts = exts;
    }

    public boolean acceptExtension(File file) {
      if (exts == null || exts.isEmpty() || file.isDirectory()) {
        return true;
      }
      for (String ext : exts) {
        if (file.getName().endsWith(ext)) {
          return true;
        }
      }
      return false;
    }

    @Override
    public boolean accept(File file) {
      return acceptExtension(file) && FileUtils.isUtf8(file);
    }
  }

  public interface Callback {

    void onResult(Map<File, List<SearchResult>> results);
  }

  public interface ErrorCallback {

    void onError(Throwable error);
  }
}
