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

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

public class DocumentPathValidatorTest {

  private Path tempRoot;
  private File homeDir;
  private File siblingHomeDir;
  private File outsideDir;
  private File grantedDir;
  private File siblingGrantedDir;
  private File nestedFile;
  private File outsideSecretFile;
  private File siblingHomeSecretFile;
  private File siblingGrantedFile;

  @Before
  public void setUp() throws IOException {
    tempRoot = Files.createTempDirectory("ide-docs-provider-test-");
    homeDir = new File(tempRoot.toFile(), "home");
    siblingHomeDir = new File(tempRoot.toFile(), "home-other");
    outsideDir = new File(tempRoot.toFile(), "outside");
    grantedDir = new File(homeDir, "project");
    siblingGrantedDir = new File(homeDir, "project-other");
    File nestedDir = new File(grantedDir, "src/main");

    assertTrue(nestedDir.mkdirs());
    assertTrue(siblingHomeDir.mkdirs());
    assertTrue(outsideDir.mkdirs());
    assertTrue(siblingGrantedDir.mkdirs());

    nestedFile = new File(nestedDir, "Main.java");
    outsideSecretFile = new File(outsideDir, "secret.txt");
    siblingHomeSecretFile = new File(siblingHomeDir, "secret.txt");
    siblingGrantedFile = new File(siblingGrantedDir, "other.txt");

    assertTrue(nestedFile.createNewFile());
    assertTrue(outsideSecretFile.createNewFile());
    assertTrue(siblingHomeSecretFile.createNewFile());
    assertTrue(siblingGrantedFile.createNewFile());
  }

  @After
  public void tearDown() throws IOException {
    if (tempRoot != null && Files.exists(tempRoot)) {
      try (Stream<Path> walk = Files.walk(tempRoot)) {
        walk.sorted(Comparator.reverseOrder())
            .forEach(
                path -> {
                  try {
                    Files.deleteIfExists(path);
                  } catch (IOException ignored) {
                    // Best-effort cleanup for temp test directory.
                  }
                });
      }
    }
  }

  private static void assertThrowsFileNotFound(ThrowingRunnable action) {
    try {
      action.run();
      fail("Expected FileNotFoundException");
    } catch (FileNotFoundException expected) {
      // Expected.
    } catch (Exception e) {
      fail("Expected FileNotFoundException, but got " + e);
    }
  }

  @FunctionalInterface
  private interface ThrowingRunnable {
    void run() throws Exception;
  }

  @Test
  public void resolveFileForDocId_allowsBaseDirAndValidNestedFile() throws Exception {
    File resolvedBase =
        DocumentPathValidator.resolveFileForDocId(homeDir, homeDir.getAbsolutePath());
    assertEquals(homeDir.getCanonicalFile(), resolvedBase);

    File resolvedNested =
        DocumentPathValidator.resolveFileForDocId(homeDir, nestedFile.getAbsolutePath());
    assertEquals(nestedFile.getCanonicalFile(), resolvedNested);
  }

  @Test
  public void resolveFileForDocId_rejectsNullBlankAndNullByte() {
    assertThrowsFileNotFound(() -> DocumentPathValidator.resolveFileForDocId(homeDir, null));
    assertThrowsFileNotFound(() -> DocumentPathValidator.resolveFileForDocId(homeDir, ""));
    assertThrowsFileNotFound(() -> DocumentPathValidator.resolveFileForDocId(homeDir, "   "));
    assertThrowsFileNotFound(
        () -> DocumentPathValidator.resolveFileForDocId(homeDir, nestedFile.getAbsolutePath() + "\0"));
    assertThrowsFileNotFound(
        () -> DocumentPathValidator.resolveFileForDocId(null, nestedFile.getAbsolutePath()));
  }

  @Test
  public void resolveFileForDocId_rejectsTraversalOutsideHome() {
    String traversalDocId = homeDir.getAbsolutePath() + "/../outside/secret.txt";
    assertThrowsFileNotFound(
        () -> DocumentPathValidator.resolveFileForDocId(homeDir, traversalDocId));

    String deepTraversalDocId = grantedDir.getAbsolutePath() + "/../../outside/secret.txt";
    assertThrowsFileNotFound(
        () -> DocumentPathValidator.resolveFileForDocId(homeDir, deepTraversalDocId));
  }

  @Test
  public void resolveFileForDocId_rejectsSiblingPrefixDirectory() {
    assertThrowsFileNotFound(
        () ->
            DocumentPathValidator.resolveFileForDocId(
                homeDir, siblingHomeSecretFile.getAbsolutePath()));
  }

  @Test
  public void resolveFileForDocId_rejectsSymlinkEscapingHome() throws IOException {
    Path symlinkToOutside = grantedDir.toPath().resolve("escape-link.txt");
    Files.createSymbolicLink(symlinkToOutside, outsideSecretFile.toPath());

    assertThrowsFileNotFound(
        () ->
            DocumentPathValidator.resolveFileForDocId(
                homeDir, symlinkToOutside.toFile().getAbsolutePath()));

    Path brokenSymlinkOutside = grantedDir.toPath().resolve("broken-escape-link.txt");
    Files.createSymbolicLink(brokenSymlinkOutside, outsideDir.toPath().resolve("nonexistent.txt"));

    assertThrowsFileNotFound(
        () ->
            DocumentPathValidator.resolveFileForDocId(
                homeDir, brokenSymlinkOutside.toFile().getAbsolutePath()));
  }

  @Test
  public void resolveFileForDocId_rejectsNonExistentFileInsideHome() {
    File missing = new File(grantedDir, "missing.txt");
    assertThrowsFileNotFound(
        () -> DocumentPathValidator.resolveFileForDocId(homeDir, missing.getAbsolutePath()));
  }

  @Test
  public void resolveFileForDocId_failsClosedOnIOException() {
    File failingBaseDir =
        new File(homeDir.getAbsolutePath()) {
          @Override
          public File getCanonicalFile() throws IOException {
            throw new IOException("Simulated canonicalization failure");
          }
        };

    assertThrowsFileNotFound(
        () ->
            DocumentPathValidator.resolveFileForDocId(
                failingBaseDir, nestedFile.getAbsolutePath()));
  }

  @Test
  public void isChildDocument_allowsSelfAndNestedDescendants() {
    assertTrue(
        DocumentPathValidator.isChildDocument(
            homeDir, grantedDir.getAbsolutePath(), grantedDir.getAbsolutePath()));
    assertTrue(
        DocumentPathValidator.isChildDocument(
            homeDir, grantedDir.getAbsolutePath(), nestedFile.getAbsolutePath()));
  }

  @Test
  public void isChildDocument_rejectsNullBlankAndNullByte() {
    assertFalse(
        DocumentPathValidator.isChildDocument(
            null, grantedDir.getAbsolutePath(), nestedFile.getAbsolutePath()));
    assertFalse(
        DocumentPathValidator.isChildDocument(homeDir, null, nestedFile.getAbsolutePath()));
    assertFalse(
        DocumentPathValidator.isChildDocument(homeDir, grantedDir.getAbsolutePath(), null));
    assertFalse(
        DocumentPathValidator.isChildDocument(homeDir, " ", nestedFile.getAbsolutePath()));
    assertFalse(
        DocumentPathValidator.isChildDocument(homeDir, grantedDir.getAbsolutePath(), ""));
    assertFalse(
        DocumentPathValidator.isChildDocument(
            homeDir, grantedDir.getAbsolutePath(), nestedFile.getAbsolutePath() + "\0"));
  }

  @Test
  public void isChildDocument_rejectsTraversalAndSiblingPrefix() {
    String outsideTraversal = grantedDir.getAbsolutePath() + "/../../outside/secret.txt";
    assertFalse(
        DocumentPathValidator.isChildDocument(
            homeDir, grantedDir.getAbsolutePath(), outsideTraversal));

    String siblingTraversal = grantedDir.getAbsolutePath() + "/../project-other/other.txt";
    assertFalse(
        DocumentPathValidator.isChildDocument(
            homeDir, grantedDir.getAbsolutePath(), siblingTraversal));

    assertFalse(
        DocumentPathValidator.isChildDocument(
            homeDir, grantedDir.getAbsolutePath(), siblingGrantedFile.getAbsolutePath()));

    assertFalse(
        DocumentPathValidator.isChildDocument(
            homeDir, homeDir.getAbsolutePath(), siblingHomeSecretFile.getAbsolutePath()));
  }

  @Test
  public void isChildDocument_rejectsSymlinksEscapingParentOrHome() throws IOException {
    Path symlinkToOutside = grantedDir.toPath().resolve("link-outside.txt");
    Files.createSymbolicLink(symlinkToOutside, outsideSecretFile.toPath());
    assertFalse(
        DocumentPathValidator.isChildDocument(
            homeDir, grantedDir.getAbsolutePath(), symlinkToOutside.toFile().getAbsolutePath()));

    Path symlinkToSibling = grantedDir.toPath().resolve("link-sibling.txt");
    Files.createSymbolicLink(symlinkToSibling, siblingGrantedFile.toPath());
    assertFalse(
        DocumentPathValidator.isChildDocument(
            homeDir, grantedDir.getAbsolutePath(), symlinkToSibling.toFile().getAbsolutePath()));
  }

  @Test
  public void isChildDocument_rejectsParentOutsideBaseDirAndFailsClosedOnIOException() {
    assertFalse(
        DocumentPathValidator.isChildDocument(
            homeDir, outsideDir.getAbsolutePath(), outsideSecretFile.getAbsolutePath()));

    File failingBaseDir =
        new File(homeDir.getAbsolutePath()) {
          @Override
          public File getCanonicalFile() throws IOException {
            throw new IOException("Simulated canonicalization failure");
          }
        };
    assertFalse(
        DocumentPathValidator.isChildDocument(
            failingBaseDir, grantedDir.getAbsolutePath(), nestedFile.getAbsolutePath()));
  }

  @Test
  public void resolveUniqueChildForCreation_allowsValidNamesAndHandlesConflicts() throws Exception {
    File first =
        DocumentPathValidator.resolveUniqueChildForCreation(homeDir, grantedDir, "App.java");
    assertEquals(new File(grantedDir.getCanonicalFile(), "App.java"), first);
    assertEquals(grantedDir.getCanonicalFile().toPath(), first.toPath().getParent());
    assertTrue(first.createNewFile());

    File second =
        DocumentPathValidator.resolveUniqueChildForCreation(homeDir, grantedDir, "App.java");
    assertEquals(new File(grantedDir.getCanonicalFile(), "App.java (2)"), second);
    assertEquals(grantedDir.getCanonicalFile().toPath(), second.toPath().getParent());
  }

  @Test
  public void resolveUniqueChildForCreation_rejectsInvalidDisplayNames() {
    String[] invalidNames = {
      null,
      "",
      ".",
      "..",
      "sub/file.txt",
      "../escape.txt",
      "sub\\file.txt",
      "..\\escape.txt",
      "bad\0name.txt"
    };
    for (String invalidName : invalidNames) {
      assertThrowsFileNotFound(
          () ->
              DocumentPathValidator.resolveUniqueChildForCreation(
                  homeDir, grantedDir, invalidName));
    }
  }

  @Test
  public void resolveUniqueChildForCreation_rejectsEscapingParentOrDanglingSymlink()
      throws IOException {
    assertThrowsFileNotFound(
        () -> DocumentPathValidator.resolveUniqueChildForCreation(homeDir, outsideDir, "a.txt"));
    assertThrowsFileNotFound(
        () -> DocumentPathValidator.resolveUniqueChildForCreation(homeDir, nestedFile, "a.txt"));

    Path symlinkParent = homeDir.toPath().resolve("link-outside-dir");
    Files.createSymbolicLink(symlinkParent, outsideDir.toPath());
    assertThrowsFileNotFound(
        () ->
            DocumentPathValidator.resolveUniqueChildForCreation(
                homeDir, symlinkParent.toFile(), "a.txt"));

    Path danglingEscapeLink = grantedDir.toPath().resolve("dangling.txt");
    Files.createSymbolicLink(danglingEscapeLink, outsideDir.toPath().resolve("created-outside.txt"));
    assertThrowsFileNotFound(
        () ->
            DocumentPathValidator.resolveUniqueChildForCreation(
                homeDir, grantedDir, "dangling.txt"));
  }

  @Test
  public void isInsideBaseDir_enforcesCanonicalContainmentAndFailsClosed() throws IOException {
    assertTrue(DocumentPathValidator.isInsideBaseDir(homeDir, homeDir));
    assertTrue(DocumentPathValidator.isInsideBaseDir(homeDir, nestedFile));
    assertFalse(DocumentPathValidator.isInsideBaseDir(homeDir, siblingHomeSecretFile));
    assertFalse(DocumentPathValidator.isInsideBaseDir(homeDir, outsideSecretFile));
    assertFalse(DocumentPathValidator.isInsideBaseDir(null, nestedFile));
    assertFalse(DocumentPathValidator.isInsideBaseDir(homeDir, null));

    Path symlinkToOutside = grantedDir.toPath().resolve("outside-link.txt");
    Files.createSymbolicLink(symlinkToOutside, outsideSecretFile.toPath());
    assertFalse(DocumentPathValidator.isInsideBaseDir(homeDir, symlinkToOutside.toFile()));

    File failingFile =
        new File(nestedFile.getAbsolutePath()) {
          @Override
          public File getCanonicalFile() throws IOException {
            throw new IOException("Simulated failure");
          }
        };
    assertFalse(DocumentPathValidator.isInsideBaseDir(homeDir, failingFile));
  }

  @Test
  public void searchDocuments_findsNestedMatchesAndSkipsOutsideSymlinksAndLoops()
      throws IOException {
    File targetInHome = new File(grantedDir, "target-inside.txt");
    assertTrue(targetInHome.createNewFile());
    File targetOutside = new File(outsideDir, "target-outside.txt");
    assertTrue(targetOutside.createNewFile());
    File targetSiblingHome = new File(siblingHomeDir, "target-sibling-home.txt");
    assertTrue(targetSiblingHome.createNewFile());

    // Symlink to outside file
    Files.createSymbolicLink(grantedDir.toPath().resolve("target-link-file.txt"), targetOutside.toPath());
    // Symlink to outside directory
    Files.createSymbolicLink(grantedDir.toPath().resolve("link-outside-dir"), outsideDir.toPath());
    // Symlink to sibling-prefix directory
    Files.createSymbolicLink(grantedDir.toPath().resolve("link-sibling-home"), siblingHomeDir.toPath());
    // Symlink loop back to homeDir
    Files.createSymbolicLink(grantedDir.toPath().resolve("loop-home"), homeDir.toPath());

    List<File> matches = DocumentPathValidator.searchDocuments(homeDir, homeDir, "target", 50);
    assertEquals(1, matches.size());
    assertEquals(targetInHome.getCanonicalFile(), matches.get(0));
  }

  @Test
  public void searchDocuments_skipsEntriesWhenCanonicalizationThrowsIOException() throws IOException {
    final File goodMatch = new File(grantedDir, "match-good.txt");
    assertTrue(goodMatch.createNewFile());

    final File failingEntry =
        new File(grantedDir, "match-failing.txt") {
          @Override
          public File getCanonicalFile() throws IOException {
            throw new IOException("Simulated canonicalization failure");
          }
        };

    final File customRoot =
        new File(grantedDir.getAbsolutePath()) {
          @Override
          public File[] listFiles() {
            return new File[] {failingEntry, goodMatch};
          }
        };

    List<File> matches = DocumentPathValidator.searchDocuments(homeDir, customRoot, "match", 50);
    assertEquals(1, matches.size());
    assertEquals(goodMatch.getCanonicalFile(), matches.get(0));
  }

  @Test
  public void searchDocuments_handlesNullListFilesSafely() {
    final File unreadableDir =
        new File(grantedDir.getAbsolutePath()) {
          @Override
          public File[] listFiles() {
            return null;
          }
        };

    List<File> matches =
        DocumentPathValidator.searchDocuments(homeDir, unreadableDir, "anything", 50);
    assertTrue(matches.isEmpty());
  }
}
