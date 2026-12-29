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

package com.itsaky.androidide.xml.internal.resources

import androidx.annotation.VisibleForTesting
import com.android.SdkConstants
import com.android.SdkConstants.FN_INTENT_ACTIONS_ACTIVITY
import com.android.SdkConstants.FN_INTENT_ACTIONS_BROADCAST
import com.android.SdkConstants.FN_INTENT_ACTIONS_SERVICE
import com.android.SdkConstants.FN_INTENT_CATEGORIES
import com.android.SdkConstants.OS_PLATFORM_ATTRS_MANIFEST_XML
import com.android.aaptcompiler.AaptResourceType
import com.android.aaptcompiler.BlameLogger
import com.android.aaptcompiler.ConfigDescription
import com.android.aaptcompiler.ResourceEntry
import com.android.aaptcompiler.ResourceName
import com.android.aaptcompiler.ResourceTable
import com.android.aaptcompiler.Source
import com.android.aaptcompiler.TableExtractor
import com.android.aaptcompiler.TableExtractorOptions
import com.android.aaptcompiler.extractPathData
import com.google.auto.service.AutoService
import com.itsaky.androidide.aapt.logging.IDELogger
import com.itsaky.androidide.layoutlib.resources.ResourceVisibility
import com.itsaky.androidide.layoutlib.resources.ResourceVisibility.PUBLIC
import com.itsaky.androidide.xml.internal.resources.DefaultResourceTableRegistry.SingleLineValueEntryType.ACTIVITY_ACTIONS
import com.itsaky.androidide.xml.internal.resources.DefaultResourceTableRegistry.SingleLineValueEntryType.BROADCAST_ACTIONS
import com.itsaky.androidide.xml.internal.resources.DefaultResourceTableRegistry.SingleLineValueEntryType.CATEGORIES
import com.itsaky.androidide.xml.internal.resources.DefaultResourceTableRegistry.SingleLineValueEntryType.FEATURES
import com.itsaky.androidide.xml.internal.resources.DefaultResourceTableRegistry.SingleLineValueEntryType.SERVICE_ACTIONS
import com.itsaky.androidide.xml.res.IResourceTable
import com.itsaky.androidide.xml.resources.ResourceTableRegistry
import com.itsaky.androidide.xml.resources.ResourceTableRegistry.Companion.PCK_ANDROID
import java.io.File
import java.io.InputStream
import java.util.concurrent.ConcurrentHashMap
import org.slf4j.LoggerFactory

/**
 * Default implementation of the [ResourceTableRegistry].
 *
 * @author Akash Yadav
 */
@AutoService(ResourceTableRegistry::class)
class DefaultResourceTableRegistry : ResourceTableRegistry {

  /**
   * Represents the type of single line entries read from files.
   *
   * @property filename The filename which contains the single-line entries.
   */
  internal enum class SingleLineValueEntryType(val filename: String) {

    ACTIVITY_ACTIONS(FN_INTENT_ACTIONS_ACTIVITY),
    BROADCAST_ACTIONS(FN_INTENT_ACTIONS_BROADCAST),
    SERVICE_ACTIONS(FN_INTENT_ACTIONS_SERVICE),
    CATEGORIES(FN_INTENT_CATEGORIES),
    FEATURES("features.txt"),
  }

  private data class FileReferenceEntry(
    val type: AaptResourceType,
    val entryName: String,
    val path: String,
  )

  private data class ExtractedResourceEntry(
    val packageName: String,
    val type: AaptResourceType,
    val entryName: String,
    val visibility: com.android.aaptcompiler.Visibility?,
    val allowNew: com.android.aaptcompiler.AllowNew?,
    val overlayable: com.android.aaptcompiler.OverlayableItem?,
    val values: List<com.android.aaptcompiler.ResourceConfigValue>,
  )

  private class PackageResourceCache(
    var resDirs: List<File>,
    val valueSnapshots: LinkedHashMap<String, List<ExtractedResourceEntry>>,
    var fileReferences: List<FileReferenceEntry>,
  )

  private val tables = ConcurrentHashMap<String, ResourceTable>()
  private val packageCaches = ConcurrentHashMap<String, PackageResourceCache>()
  private val packageLocks = ConcurrentHashMap<String, Any>()
  private val platformTables = ConcurrentHashMap<String, ResourceTable>()
  private val platformLocks = ConcurrentHashMap<String, Any>()
  private val manifestAttrs = ConcurrentHashMap<String, ResourceTable>()
  private val manifestAttrLocks = ConcurrentHashMap<String, Any>()
  private val singleLineValueEntries =
    ConcurrentHashMap<String, ConcurrentHashMap<SingleLineValueEntryType, List<String>>>()

  @VisibleForTesting internal var extractStreamObserver: ((InputStream) -> Unit)? = null

  @VisibleForTesting internal var extractFileObserver: ((File) -> Unit)? = null

  @VisibleForTesting internal var fileReferenceScanObserver: ((File) -> Unit)? = null

  companion object {

    private val log = LoggerFactory.getLogger(DefaultResourceTableRegistry::class.java)
  }

  @Volatile override var isLoggingEnabled: Boolean = true

  private fun lockForPackage(name: String): Any = packageLocks.computeIfAbsent(name) { Any() }

  private fun normalizePath(file: File): String =
    file.toPath().toAbsolutePath().normalize().toString()

  override fun forPackage(name: String, vararg resDirs: File): ResourceTable? {
    return forPackage(name, isLoggingEnabled, *resDirs)
  }

  override fun forPackage(
    name: String,
    isLoggingEnabled: Boolean,
    vararg resDirs: File,
  ): ResourceTable? {
    if (name == PCK_ANDROID) {
      val dir = resDirs.firstOrNull() ?: return null
      return platformResourceTable(dir, isLoggingEnabled)
    }

    tables[name]?.let {
      return it
    }

    if (resDirs.isEmpty()) {
      return null
    }

    return synchronized(lockForPackage(name)) {
      tables[name]?.let {
        return@synchronized it
      }

      val cache = buildPackageCache(resDirs.toList(), isLoggingEnabled)
      val table = assembleTable(name, cache)
      packageCaches[name] = cache
      tables[name] = table
      table
    }
  }

  override fun updateResourceFile(
    packageName: String,
    file: File,
    vararg resDirs: File,
  ): ResourceTable? {
    if (packageName == PCK_ANDROID) {
      return forPackage(packageName, *resDirs)
    }

    return synchronized(lockForPackage(packageName)) {
      val existingCache = packageCaches[packageName]
      if (existingCache == null) {
        if (resDirs.isEmpty()) {
          return@synchronized null
        }

        val cache = buildPackageCache(resDirs.toList(), isLoggingEnabled)
        if (file.exists() && file.isFile && file.extension == "xml") {
          val key = normalizePath(file)
          if (!cache.valueSnapshots.containsKey(key)) {
            parseValueFile(file, loggingEnabled = isLoggingEnabled)?.let {
              cache.valueSnapshots[key] = it
            }
          }
        }

        val table = assembleTable(packageName, cache)
        packageCaches[packageName] = cache
        tables[packageName] = table
        return@synchronized table
      }

      val key = normalizePath(file)
      if (!file.exists() || !file.isFile) {
        existingCache.valueSnapshots.remove(key)
      } else if (file.extension == "xml") {
        val snapshot = parseValueFile(file, loggingEnabled = isLoggingEnabled)
        if (snapshot != null) {
          existingCache.valueSnapshots[key] = snapshot
        } else {
          existingCache.valueSnapshots.remove(key)
        }
      }

      val newTable = assembleTable(packageName, existingCache)
      tables[packageName] = newTable
      newTable
    }
  }

  override fun updateFileReferences(packageName: String, vararg resDirs: File): ResourceTable? {
    if (packageName == PCK_ANDROID) {
      return forPackage(packageName, *resDirs)
    }

    return synchronized(lockForPackage(packageName)) {
      val existingCache = packageCaches[packageName]
      if (existingCache == null) {
        if (resDirs.isEmpty()) {
          return@synchronized null
        }

        val cache = buildPackageCache(resDirs.toList(), isLoggingEnabled)
        val table = assembleTable(packageName, cache)
        packageCaches[packageName] = cache
        tables[packageName] = table
        return@synchronized table
      }

      val effectiveResDirs = if (resDirs.isNotEmpty()) resDirs.toList() else existingCache.resDirs
      existingCache.resDirs = effectiveResDirs
      existingCache.fileReferences = scanFileReferences(effectiveResDirs, isLoggingEnabled)

      val newTable = assembleTable(packageName, existingCache)
      tables[packageName] = newTable
      newTable
    }
  }

  override fun refreshPackage(packageName: String, vararg resDirs: File): ResourceTable? {
    if (packageName == PCK_ANDROID) {
      return forPackage(packageName, *resDirs)
    }

    return synchronized(lockForPackage(packageName)) {
      val existingCache = packageCaches[packageName]
      val effectiveResDirs =
        if (resDirs.isNotEmpty()) resDirs.toList()
        else existingCache?.resDirs ?: return@synchronized null
      if (effectiveResDirs.isEmpty()) {
        return@synchronized null
      }

      val newCache = buildPackageCache(effectiveResDirs, isLoggingEnabled)
      existingCache?.valueSnapshots?.keys?.forEach { trackedPath ->
        if (!newCache.valueSnapshots.containsKey(trackedPath)) {
          val trackedFile = File(trackedPath)
          if (trackedFile.exists() && trackedFile.isFile && trackedFile.extension == "xml") {
            parseValueFile(trackedFile, loggingEnabled = isLoggingEnabled)?.let {
              newCache.valueSnapshots[trackedPath] = it
            }
          }
        }
      }

      val newTable = assembleTable(packageName, newCache)
      packageCaches[packageName] = newCache
      tables[packageName] = newTable
      newTable
    }
  }

  override fun forPlatformDir(platform: File): IResourceTable? {
    getManifestAttrTable(platform)
    getActivityActions(platform)
    getBroadcastActions(platform)
    getServiceActions(platform)
    getCategories(platform)
    getFeatures(platform)
    return super.forPlatformDir(platform)
  }

  override fun getManifestAttrTable(platform: File): ResourceTable? {
    manifestAttrs[platform.path]?.let {
      return it
    }

    return synchronized(manifestAttrLocks.computeIfAbsent(platform.path) { Any() }) {
      manifestAttrs[platform.path]?.let {
        return@synchronized it
      }
      createManifestAttrTable(platform, isLoggingEnabled)?.also {
        it.packages.firstOrNull()?.name = PCK_ANDROID
        manifestAttrs[platform.path] = it
      }
    }
  }

  override fun getActivityActions(platform: File): List<String> {
    return getSingleLineEntry(platform, ACTIVITY_ACTIONS)
  }

  override fun getBroadcastActions(platform: File): List<String> {
    return getSingleLineEntry(platform, BROADCAST_ACTIONS)
  }

  override fun getServiceActions(platform: File): List<String> {
    return getSingleLineEntry(platform, SERVICE_ACTIONS)
  }

  override fun getCategories(platform: File): List<String> {
    return getSingleLineEntry(platform, CATEGORIES)
  }

  override fun getFeatures(platform: File): List<String> {
    return getSingleLineEntry(platform, FEATURES)
  }

  override fun removeTable(packageName: String) {
    synchronized(lockForPackage(packageName)) {
      tables.remove(packageName)
      packageCaches.remove(packageName)
    }
  }

  override fun clear() {
    tables.clear()
    packageCaches.clear()
  }

  private fun getSingleLineEntry(platform: File, type: SingleLineValueEntryType): List<String> {
    val entries = singleLineValueEntries.computeIfAbsent(platform.path) { ConcurrentHashMap() }
    entries[type]?.let {
      return it
    }
    return entries.computeIfAbsent(type) { readSingleLineEntries(platform, type) }
  }

  private fun readSingleLineEntries(platform: File, type: SingleLineValueEntryType): List<String> {
    val file = File(platform, "${SdkConstants.FD_DATA}/${type.filename}")
    if (!file.exists() || !file.canRead()) {
      return emptyList()
    }

    return file.readLines()
  }

  private fun createManifestAttrTable(platform: File, loggingEnabled: Boolean): ResourceTable? {
    val attrs = File(platform, OS_PLATFORM_ATTRS_MANIFEST_XML)
    if (!attrs.exists()) {
      return null
    }

    val logger = BlameLogger(IDELogger)
    val table = ResourceTable(logger = logger)
    val options = getDefaultOptions()
    extractTable(attrs, table, options, logger, loggingEnabled)

    return table
  }

  private fun platformResourceTable(dir: File, loggingEnabled: Boolean): ResourceTable? {
    platformTables[dir.path]?.let {
      return it
    }

    return synchronized(platformLocks.computeIfAbsent(dir.path) { Any() }) {
      platformTables[dir.path]?.let {
        return@synchronized it
      }
      createTable(loggingEnabled, dir)?.also { table ->
        table.packages.firstOrNull()?.name = PCK_ANDROID
        addFileReferences(table, PCK_ANDROID, dir, loggingEnabled)
        platformTables[dir.path] = table
      }
    }
  }

  private fun buildPackageCache(
    resDirs: List<File>,
    loggingEnabled: Boolean = isLoggingEnabled,
  ): PackageResourceCache {
    if (loggingEnabled) {
      log.info("Creating resource table for {} resource directories", resDirs.size)
    }

    val logger = BlameLogger(IDELogger)
    val options = getDefaultOptions()
    val valueSnapshots = LinkedHashMap<String, List<ExtractedResourceEntry>>()

    for (resDir in resDirs) {
      val values = File(resDir, SdkConstants.FD_RES_VALUES)
      if (!values.exists() || !values.isDirectory) {
        continue
      }

      values.listFiles()?.forEach { file ->
        if (file.isDirectory || file.extension != "xml") {
          return@forEach
        }
        parseValueFile(file, options, logger, loggingEnabled)?.let { snapshot ->
          valueSnapshots[normalizePath(file)] = snapshot
        }
      }
    }

    val fileReferences = scanFileReferences(resDirs, loggingEnabled)
    return PackageResourceCache(resDirs, valueSnapshots, fileReferences)
  }

  private fun parseValueFile(
    file: File,
    options: TableExtractorOptions = getDefaultOptions(),
    logger: BlameLogger = BlameLogger(IDELogger),
    loggingEnabled: Boolean = isLoggingEnabled,
  ): List<ExtractedResourceEntry>? {
    if (file.path.endsWith(OS_PLATFORM_ATTRS_MANIFEST_XML)) {
      return null
    }

    val snapshotTable = ResourceTable()
    extractTable(file, snapshotTable, options, logger, loggingEnabled)

    val extracted = mutableListOf<ExtractedResourceEntry>()
    for (pkg in snapshotTable.packages) {
      for (type in AaptResourceType.values()) {
        val group = pkg.findGroup(type) ?: continue
        for (entry in group.findEntries { true }) {
          val resEntry = entry as ResourceEntry
          extracted.add(
            ExtractedResourceEntry(
              packageName = pkg.name,
              type = type,
              entryName = resEntry.name,
              visibility =
                if (resEntry.visibility.level != ResourceVisibility.UNDEFINED) resEntry.visibility
                else null,
              allowNew = resEntry.allowNew,
              overlayable = resEntry.overlayable,
              values = resEntry.values.toList(),
            )
          )
        }
      }
    }
    return extracted
  }

  private fun scanFileReferences(
    resDirs: List<File>,
    loggingEnabled: Boolean = isLoggingEnabled,
  ): List<FileReferenceEntry> {
    val references = mutableListOf<FileReferenceEntry>()
    for (resDir in resDirs) {
      fileReferenceScanObserver?.invoke(resDir)
      resDir.listFiles()?.forEach { dir ->
        if (dir.name.startsWith(SdkConstants.FD_RES_VALUES)) {
          return@forEach
        }

        dir.listFiles()?.forEach { file ->
          var typeName = dir.name
          if (typeName.contains('-')) {
            typeName = typeName.substringBefore('-')
          }

          val type =
            try {
              AaptResourceType.valueOf(typeName.uppercase())
            } catch (error: Exception) {
              if (loggingEnabled) {
                log.warn("Unknown resource type: {} :: {}", typeName.uppercase(), error.message)
              }
              AaptResourceType.UNKNOWN
            }

          references.add(FileReferenceEntry(type, file.nameWithoutExtension, file.path))
        }
      }
    }
    return references
  }

  private fun assembleTable(packageName: String, cache: PackageResourceCache): ResourceTable {
    val table = ResourceTable()

    for (entries in cache.valueSnapshots.values) {
      for (item in entries) {
        val targetPck = if (item.packageName.isEmpty()) packageName else item.packageName
        val resName = ResourceName(targetPck, item.type, item.entryName)

        item.visibility?.let { table.setVisibilityMangled(resName, it) }
        item.allowNew?.let { table.setAllowNewMangled(resName, it) }
        item.overlayable?.let { table.setOverlayableMangled(resName, it) }

        for (configValue in item.values) {
          val value = configValue.value ?: continue
          table.addResourceMangled(resName, configValue.config, configValue.product, value)
        }
      }
    }

    table.packages.firstOrNull { it.name.isEmpty() }?.name = packageName

    for (ref in cache.fileReferences) {
      val resName = ResourceName(packageName, ref.type, ref.entryName)
      table.addFileReference(resName, ConfigDescription(), Source(ref.path), ref.path)
    }

    return table
  }

  private fun createTable(loggingEnabled: Boolean, vararg resDirs: File): ResourceTable? {
    if (resDirs.isEmpty()) {
      return null
    }

    if (loggingEnabled) {
      log.info("Creating resource table for {} resource directories", resDirs.size)
    }

    val logger = BlameLogger(IDELogger)
    val table = ResourceTable()
    val options = getDefaultOptions()

    for (resDir in resDirs) {
      val values = File(resDir, "values")
      if (!values.exists() || !values.isDirectory) {
        continue
      }
      updateFromDirectory(values, table, options, logger, loggingEnabled)
    }

    return table
  }

  private fun addFileReferences(
    table: ResourceTable,
    pck: String,
    resDir: File,
    loggingEnabled: Boolean,
  ) {
    resDir.listFiles()?.forEach { dir ->
      if (dir.name.startsWith(SdkConstants.FD_RES_VALUES)) {
        return@forEach
      }

      dir.listFiles()?.forEach { file ->
        var typeName = dir.name
        if (typeName.contains('-')) {
          typeName = typeName.substringBefore('-')
        }

        val type =
          try {
            AaptResourceType.valueOf(typeName.uppercase())
          } catch (error: Exception) {
            if (loggingEnabled) {
              log.warn("Unknown resource type: {} :: {}", typeName.uppercase(), error.message)
            }
            AaptResourceType.UNKNOWN
          }
        val resName = ResourceName(pck, type, file.nameWithoutExtension)
        table.addFileReference(resName, ConfigDescription(), Source(file.path), file.path)
      }
    }
  }

  private fun getDefaultOptions(): TableExtractorOptions {
    return TableExtractorOptions(
      translatable = true,
      errorOnPositionalArgs = false,
      visibility = PUBLIC,
    )
  }

  private fun updateFromDirectory(
    directory: File,
    table: ResourceTable,
    options: TableExtractorOptions,
    logger: BlameLogger = BlameLogger(IDELogger),
    loggingEnabled: Boolean = isLoggingEnabled,
  ) {
    directory.listFiles()?.forEach {
      if (it.isDirectory || it.extension != "xml") {
        return@forEach
      }

      updateFromFile(it, table, options, logger, loggingEnabled)
    }
  }

  private fun updateFromFile(
    it: File,
    table: ResourceTable,
    options: TableExtractorOptions,
    logger: BlameLogger,
    loggingEnabled: Boolean,
  ) {

    if (it.path.endsWith(OS_PLATFORM_ATTRS_MANIFEST_XML)) {
      // This is stored in another resource table
      return
    }

    extractTable(it, table, options, logger, loggingEnabled)
    return
  }

  private fun extractTable(
    file: File,
    table: ResourceTable,
    options: TableExtractorOptions,
    logger: BlameLogger,
    loggingEnabled: Boolean,
  ) {
    val pathData = extractPathData(file)
    if (pathData.extension != "xml") {
      // Cannot parse any other file types
      return
    }

    extractFileObserver?.invoke(pathData.file)

    val extractor =
      TableExtractor(
        table = table,
        source = pathData.source,
        config = pathData.config,
        options = options,
        logger = logger,
      )

    pathData.file.inputStream().buffered().use { stream ->
      extractStreamObserver?.invoke(stream)
      try {
        extractor.extract(stream)
      } catch (err: Exception) {
        if (loggingEnabled) {
          log.warn("Failed to compile {}", pathData.file)
        }
      }
    }
  }
}
