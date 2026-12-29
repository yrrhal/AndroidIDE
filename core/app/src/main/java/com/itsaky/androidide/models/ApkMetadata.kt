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
package com.itsaky.androidide.models

import android.os.Build
import com.google.gson.JsonParseException
import com.google.gson.annotations.SerializedName
import com.itsaky.androidide.utils.JSONUtility.gson
import com.itsaky.androidide.utils.ListingFileRedirect.getListingFile
import org.slf4j.LoggerFactory
import java.io.File
import java.io.FileNotFoundException
import java.io.FileReader
import java.io.IOException

class ApkMetadata {

  @SerializedName("version")
  var version = 0

  @SerializedName("artifactType")
  var artifactType: ArtifactType? = null

  @SerializedName("applicationId")
  var applicationId: String? = null

  @SerializedName("variantName")
  var variantName: String? = null

  @SerializedName("elements")
  var elements: List<MetadataElement>? = null

  @SerializedName("elementType")
  var elementType: String? = null

  companion object {

    private val log = LoggerFactory.getLogger(ApkMetadata::class.java)

    @JvmOverloads
    fun findApkFile(
      listingFIle: File,
      supportedAbis: Array<String> = Build.SUPPORTED_ABIS ?: emptyArray()
    ): File? {
      return try {
        // This sometimes might be a redirect to the listing file
        // So we have to handle this case too.
        val redirectedFile = getListingFile(listingFIle).absoluteFile
        val dir = redirectedFile.parentFile

        FileReader(redirectedFile).use {
          val metadata = gson.fromJson(it, ApkMetadata::class.java)
          if (!isValid(metadata)) {
            log.warn("Invalid APK metadata: {}", metadata)
            return@use null
          }

          var bestAbiPriority = Int.MAX_VALUE
          var bestAbiApk: File? = null
          var universalApk: File? = null

          for (element in metadata.elements!!) {
            val outputFile = element.outputFile
            if (outputFile == null) {
              log.warn("No output file specified in APK metadata element: {}", element)
              continue
            }

            if (!outputFile.endsWith(".apk")) {
              continue
            }

            val apk = File(dir, outputFile)
            if (!apk.exists() || !apk.isFile) {
              continue
            }

            val abiFilters = element.filters.orEmpty().filter { filter ->
              filter.filterType.equals(MetadataFilter.TYPE_ABI, ignoreCase = true)
            }

            if (abiFilters.isEmpty()) {
              if (universalApk == null) {
                universalApk = apk
              }
            } else {
              for (filter in abiFilters) {
                val abi = filter.identifier ?: continue
                val priority = supportedAbis.indexOf(abi)
                if (priority in 0 until bestAbiPriority) {
                  bestAbiPriority = priority
                  bestAbiApk = apk
                }
              }
            }
          }

          val selectedApk = bestAbiApk ?: universalApk
          if (selectedApk != null) {
            log.info("Found apk in metadata: {}", selectedApk)
          } else {
            log.warn(
              "No compatible APK found in metadata for supported ABIs: {}",
              supportedAbis.contentToString()
            )
          }

          return@use selectedApk
        }
      } catch (e: FileNotFoundException) {
        log.error("Metadata file not found...", e)
        null
      } catch (e: JsonParseException) {
        log.error("Failed to parse APK metadata...", e)
        null
      } catch (e: IOException) {
        log.error("Failed to read APK metadata...", e)
        null
      }
    }

    private fun isValid(metadata: ApkMetadata?): Boolean {
      // Null checks
      if (metadata?.artifactType?.type == null || metadata.elements == null) {
        log.warn("APK metadata null check failed. Metadata: {}", metadata)
        return false
      }

      val type = metadata.artifactType
      val elements = metadata.elements
      if (type!!.type != ArtifactType.TYPE_APK) {
        log.warn("Artifact is not of type APK. Metadata: {}", metadata)
        return false
      }
      if (elements!!.isEmpty()) {
        log.warn("No output elements found for metadata: {}", metadata)
        return false
      }
      var atLeastOneApk = false
      for (element in elements) {
        if (element.outputFile?.endsWith(".apk") != true) {
          log.warn("Skipping output element because file is not APK: {}", element)
          continue
        }
        atLeastOneApk = true
        break
      }
      log.debug("Output metadata validation succeeded")
      return atLeastOneApk
    }
  }

  override fun toString(): String {
    return "ApkMetadata(version=$version, artifactType=$artifactType, applicationId=$applicationId, variantName=$variantName, elements=$elements, elementType=$elementType)"
  }

  override fun equals(other: Any?): Boolean {
    if (this === other) return true
    if (other !is ApkMetadata) return false

    if (version != other.version) return false
    if (artifactType != other.artifactType) return false
    if (applicationId != other.applicationId) return false
    if (variantName != other.variantName) return false
    if (elements != other.elements) return false
    if (elementType != other.elementType) return false

    return true
  }

  override fun hashCode(): Int {
    var result = version
    result = 31 * result + (artifactType?.hashCode() ?: 0)
    result = 31 * result + (applicationId?.hashCode() ?: 0)
    result = 31 * result + (variantName?.hashCode() ?: 0)
    result = 31 * result + (elements?.hashCode() ?: 0)
    result = 31 * result + (elementType?.hashCode() ?: 0)
    return result
  }
}
