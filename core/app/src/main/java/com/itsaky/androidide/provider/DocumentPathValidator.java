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

package com.itsaky.androidide.provider;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Pure-Java canonical path validation helpers for {@link IDEDocumentsProvider}.
 *
 * <p>All containment checks canonicalize both the base directory and target paths and compare them
 * using {@link Path#startsWith(Path)} component matching to prevent path traversal, sibling-prefix
 * bypasses, and symlink escapes.
 */
final class DocumentPathValidator {

  private DocumentPathValidator() {}

  /**
   * Resolves the canonical {@link Path} for {@code baseDir}.
   *
   * @throws IOException if {@code baseDir} is null or cannot be canonicalized.
   */
  static Path resolveCanonicalBasePath(File baseDir) throws IOException {
    if (baseDir == null) {
      throw new IOException("Base directory is null");
    }
    return baseDir.getCanonicalFile().toPath();
  }

  /**
   * Returns {@code true} iff both {@code baseDir} and {@code target} canonicalize cleanly and
   * {@code target}'s canonical path is contained within {@code baseDir}'s canonical path.
   *
   * <p>Fails closed (returns {@code false}) on null inputs, {@link IOException}, or {@link
   * InvalidPathException}.
   */
  static boolean isInsideBaseDir(File baseDir, File target) {
    if (baseDir == null || target == null) {
      return false;
    }
    try {
      final Path basePath = resolveCanonicalBasePath(baseDir);
      final Path targetPath = target.getCanonicalFile().toPath();
      return targetPath.startsWith(basePath);
    } catch (IOException | InvalidPathException e) {
      return false;
    }
  }

  /**
   * Resolves {@code docId} to an existing canonical {@link File} contained within {@code baseDir}.
   *
   * @throws FileNotFoundException if {@code docId} is null/blank/invalid, resolves outside {@code
   *     baseDir}, cannot be canonicalized, or does not exist.
   */
  static File resolveFileForDocId(File baseDir, String docId) throws FileNotFoundException {
    if (docId == null || docId.trim().isEmpty() || docId.indexOf('\0') >= 0) {
      throw new FileNotFoundException("Invalid document ID");
    }
    try {
      final Path basePath = resolveCanonicalBasePath(baseDir);
      final File canonicalFile = new File(docId).getCanonicalFile();
      final Path targetPath = canonicalFile.toPath();
      if (!targetPath.startsWith(basePath)) {
        throw new FileNotFoundException("Document outside allowed directory: " + docId);
      }
      if (!canonicalFile.exists()) {
        throw new FileNotFoundException(canonicalFile.getAbsolutePath() + " not found");
      }
      return canonicalFile;
    } catch (FileNotFoundException e) {
      throw e;
    } catch (IOException | InvalidPathException e) {
      final FileNotFoundException fnfe =
          new FileNotFoundException("Failed to resolve document ID: " + docId);
      fnfe.initCause(e);
      throw fnfe;
    }
  }

  /**
   * Returns {@code true} iff both {@code parentDocumentId} and {@code documentId} resolve inside
   * {@code baseDir} and {@code documentId}'s canonical path is contained within {@code
   * parentDocumentId}'s canonical path.
   *
   * <p>Fails closed (returns {@code false}) on null/blank inputs, {@link IOException}, or {@link
   * InvalidPathException}.
   */
  static boolean isChildDocument(File baseDir, String parentDocumentId, String documentId) {
    if (baseDir == null
        || parentDocumentId == null
        || documentId == null
        || parentDocumentId.trim().isEmpty()
        || documentId.trim().isEmpty()
        || parentDocumentId.indexOf('\0') >= 0
        || documentId.indexOf('\0') >= 0) {
      return false;
    }
    try {
      final Path basePath = resolveCanonicalBasePath(baseDir);
      final Path parentPath = new File(parentDocumentId).getCanonicalFile().toPath();
      final Path childPath = new File(documentId).getCanonicalFile().toPath();
      return parentPath.startsWith(basePath)
          && childPath.startsWith(basePath)
          && childPath.startsWith(parentPath);
    } catch (IOException | InvalidPathException e) {
      return false;
    }
  }

  /**
   * Validates that {@code displayName} is a single safe path component (non-null, non-empty, not
   * {@code .} or {@code ..}, and containing no {@code /}, {@code \}, or NUL characters).
   *
   * @throws FileNotFoundException if {@code displayName} is invalid.
   */
  static void validateDisplayName(String displayName) throws FileNotFoundException {
    if (displayName == null
        || displayName.isEmpty()
        || ".".equals(displayName)
        || "..".equals(displayName)
        || displayName.indexOf('/') >= 0
        || displayName.indexOf('\\') >= 0
        || displayName.indexOf('\0') >= 0) {
      throw new FileNotFoundException("Invalid display name: " + displayName);
    }
  }

  /**
   * Resolves a unique canonical child {@link File} directly inside {@code parentDir} (which itself
   * must be an existing directory contained within {@code baseDir}), appending a numeric conflict
   * suffix if needed.
   *
   * @throws FileNotFoundException if {@code parentDir} or {@code displayName} is invalid, or if the
   *     resolved child would escape {@code parentDir} or {@code baseDir}.
   */
  static File resolveUniqueChildForCreation(File baseDir, File parentDir, String displayName)
      throws FileNotFoundException {
    validateDisplayName(displayName);
    if (parentDir == null) {
      throw new FileNotFoundException("Parent directory is null");
    }
    try {
      final Path basePath = resolveCanonicalBasePath(baseDir);
      final File canonicalParent = parentDir.getCanonicalFile();
      final Path parentPath = canonicalParent.toPath();
      if (!parentPath.startsWith(basePath) || !canonicalParent.isDirectory()) {
        throw new FileNotFoundException("Invalid parent directory: " + parentDir.getPath());
      }

      String candidateName = displayName;
      int noConflictId = 2;
      while (true) {
        final File rawCandidate = new File(canonicalParent, candidateName);
        final Path rawCandidatePath = rawCandidate.toPath();
        if (Files.isSymbolicLink(rawCandidatePath)) {
          final Path linkTarget =
              parentPath.resolve(Files.readSymbolicLink(rawCandidatePath)).normalize();
          if (!linkTarget.startsWith(basePath) || !parentPath.equals(linkTarget.getParent())) {
            throw new FileNotFoundException(
                "Resolved document path escapes parent directory: " + candidateName);
          }
        }
        final File canonicalCandidate = rawCandidate.getCanonicalFile();
        final Path candidatePath = canonicalCandidate.toPath();
        if (!candidatePath.startsWith(basePath) || !parentPath.equals(candidatePath.getParent())) {
          throw new FileNotFoundException(
              "Resolved document path escapes parent directory: " + candidateName);
        }
        if (!canonicalCandidate.exists()
            && !Files.exists(rawCandidatePath, LinkOption.NOFOLLOW_LINKS)) {
          return canonicalCandidate;
        }
        candidateName = displayName + " (" + noConflictId++ + ")";
      }
    } catch (FileNotFoundException e) {
      throw e;
    } catch (IOException | InvalidPathException e) {
      final FileNotFoundException fnfe =
          new FileNotFoundException("Failed to resolve child document path: " + displayName);
      fnfe.initCause(e);
      throw fnfe;
    }
  }

  /**
   * Searches under {@code rootDir} for non-directory files whose lowercased name contains {@code
   * query}, returning up to {@code maxResults} matches.
   *
   * <p>Every visited entry must canonicalize inside both {@code baseDir} and {@code rootDir}; any
   * entry outside those bounds or failing canonicalization with {@link IOException} is skipped
   * (fail-closed). Null returns from {@link File#listFiles()} are handled safely, and canonical
   * directory paths are tracked to avoid symlink cycles.
   */
  static List<File> searchDocuments(File baseDir, File rootDir, String query, int maxResults) {
    final List<File> matches = new ArrayList<>();
    if (baseDir == null || rootDir == null || query == null || maxResults <= 0) {
      return matches;
    }

    final Path basePath;
    final Path rootPath;
    try {
      basePath = resolveCanonicalBasePath(baseDir);
      rootPath = rootDir.getCanonicalFile().toPath();
    } catch (IOException | InvalidPathException e) {
      return matches;
    }
    if (!rootPath.startsWith(basePath)) {
      return matches;
    }

    final String normalizedQuery = query.toLowerCase(Locale.ROOT);
    final LinkedList<File> pending = new LinkedList<>();
    final Set<Path> visitedDirs = new HashSet<>();
    pending.add(rootDir);

    while (!pending.isEmpty() && matches.size() < maxResults) {
      final File file = pending.removeFirst();
      File canonicalFile = null;
      Path canonicalPath = null;
      boolean isInsideHome;
      try {
        canonicalFile = file.getCanonicalFile();
        canonicalPath = canonicalFile.toPath();
        isInsideHome = canonicalPath.startsWith(basePath) && canonicalPath.startsWith(rootPath);
      } catch (IOException | InvalidPathException e) {
        isInsideHome = false;
      }

      if (isInsideHome) {
        if (canonicalFile.isDirectory()) {
          if (visitedDirs.add(canonicalPath)) {
            final File[] children = file.listFiles();
            if (children != null) {
              Collections.addAll(pending, children);
            }
          }
        } else if (file.getName().toLowerCase(Locale.ROOT).contains(normalizedQuery)) {
          matches.add(canonicalFile);
        }
      }
    }

    return matches;
  }
}
