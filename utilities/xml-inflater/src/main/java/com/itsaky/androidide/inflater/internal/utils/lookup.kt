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

package com.itsaky.androidide.inflater.internal.utils

import com.android.SdkConstants
import com.android.aaptcompiler.AaptResourceType
import com.android.aaptcompiler.AttributeResource
import com.android.aaptcompiler.ConfigDescription
import com.android.aaptcompiler.ResourceName
import com.itsaky.androidide.inflater.utils.module
import com.itsaky.androidide.xml.res.IResourceEntry
import com.itsaky.androidide.xml.res.IResourceGroup
import com.itsaky.androidide.xml.res.IResourceTable
import com.itsaky.androidide.xml.res.IResourceTablePackage
import org.slf4j.LoggerFactory

private val log = LoggerFactory.getLogger("ParseLookupUtils")

internal data class LookupResult(
  val table: IResourceTable,
  val group: IResourceGroup,
  val pack: IResourceTablePackage,
  val entry: IResourceEntry
)

internal fun lookupUnqualifedResource(
  type: AaptResourceType,
  name: String,
  value: String?
): LookupResult? {
  if (name.isBlank()) {
    throw IllegalArgumentException("Cannot parse resource reference: '$value'")
  }
  val (table, group, pack, entry) =
    findUnqualifiedResourceEntry(type, name)
      ?: run {
        log.warn("Unable to find resource entry '{}'", value)
        return null
      }

  return LookupResult(table, group, pack, entry)
}

internal fun findUnqualifiedResourceEntry(type: AaptResourceType, name: String): LookupResult? {
  return findUnqualifiedResourceEntry(type, name, module.getAllResourceTables())
}

internal fun findUnqualifiedResourceEntry(
  type: AaptResourceType,
  name: String,
  tables: Iterable<IResourceTable>
): LookupResult? {
  for (table in tables) {
    for (pck in table.packages) {
      if (pck.name == SdkConstants.ANDROID_PKG) {
        // Do not look in 'android' package
        continue
      }

      val group = pck.findGroup(type) ?: continue
      val entry = group.findEntry(name) ?: continue
      return LookupResult(table, group, pck, entry)
    }
  }
  return null
}

internal fun findQualifedResourceEntry(
  pack: String,
  type: AaptResourceType,
  name: String
): IResourceEntry? {
  return module
    .findResourceTableForPackage(pack, type)
    ?.findResource(ResourceName(pack, type, name))
    ?.entry
}

internal fun findAttributeResource(
  pck: String?,
  type: AaptResourceType,
  name: String
): AttributeResource? {
  val entry =
    if (pck == null) {
      (findUnqualifiedResourceEntry(type, name) ?: return null).entry
    } else findQualifedResourceEntry(pck, type, name)

  return entry?.findValue(ConfigDescription())?.value as? AttributeResource
}
