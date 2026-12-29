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

package com.itsaky.androidide.tooling.api.util

import com.google.common.truth.Truth.assertThat
import com.google.gson.GsonBuilder
import com.google.gson.JsonParseException
import com.google.gson.JsonParser
import org.junit.Assert.assertThrows
import org.junit.Test

class RuntimeTypeAdapterFactoryTest {

  abstract class Shape(val x: Int = 0, val y: Int = 0)
  class Circle(val radius: Int, x: Int = 0, y: Int = 0) : Shape(x, y)
  class Rectangle(val width: Int, val height: Int, x: Int = 0, y: Int = 0) : Shape(x, y)
  class UnregisteredShape : Shape()
  class ConflictingShape(val type: String = "custom") : Shape()

  @Test
  fun `serializes and deserializes polymorphic subtypes with default type field`() {
    val factory = RuntimeTypeAdapterFactory.of(Shape::class.java)
      .registerSubtype(Circle::class.java)
      .registerSubtype(Rectangle::class.java, "Rect")
    val gson = GsonBuilder().registerTypeAdapterFactory(factory).create()

    val circleJson = gson.toJson(Circle(radius = 5, x = 1, y = 2), Shape::class.java)
    val circleObj = JsonParser.parseString(circleJson).asJsonObject
    assertThat(circleObj.get("type").asString).isEqualTo("Circle")
    assertThat(circleObj.get("radius").asInt).isEqualTo(5)

    val restoredCircle = gson.fromJson(circleJson, Shape::class.java)
    assertThat(restoredCircle).isInstanceOf(Circle::class.java)
    assertThat((restoredCircle as Circle).radius).isEqualTo(5)
    assertThat(restoredCircle.x).isEqualTo(1)
    assertThat(restoredCircle.y).isEqualTo(2)

    val rectJson = gson.toJson(Rectangle(width = 10, height = 20), Shape::class.java)
    val restoredRect = gson.fromJson(rectJson, Shape::class.java)
    assertThat(restoredRect).isInstanceOf(Rectangle::class.java)
    assertThat((restoredRect as Rectangle).width).isEqualTo(10)
    assertThat(restoredRect.height).isEqualTo(20)
  }

  @Test
  fun `handles null values safely`() {
    val factory = RuntimeTypeAdapterFactory.of(Shape::class.java)
      .registerSubtype(Circle::class.java)
    val gson = GsonBuilder().registerTypeAdapterFactory(factory).create()

    assertThat(gson.toJson(null, Shape::class.java)).isEqualTo("null")
    assertThat(gson.fromJson("null", Shape::class.java)).isNull()
  }

  @Test
  fun `maintainType preserves type field in POJO`() {
    val factory = RuntimeTypeAdapterFactory.of(Shape::class.java, "type", true)
      .registerSubtype(ConflictingShape::class.java, "custom")
    val gson = GsonBuilder().registerTypeAdapterFactory(factory).create()

    val json = gson.toJson(ConflictingShape("custom"), Shape::class.java)
    val restored = gson.fromJson(json, Shape::class.java)
    assertThat(restored).isInstanceOf(ConflictingShape::class.java)
    assertThat((restored as ConflictingShape).type).isEqualTo("custom")
  }

  @Test
  fun `throws on duplicate subtype or label registration`() {
    val factory = RuntimeTypeAdapterFactory.of(Shape::class.java)
      .registerSubtype(Circle::class.java, "C")

    assertThrows(IllegalArgumentException::class.java) {
      factory.registerSubtype(Circle::class.java, "Other")
    }
    assertThrows(IllegalArgumentException::class.java) {
      factory.registerSubtype(Rectangle::class.java, "C")
    }
  }

  @Test
  fun `throws JsonParseException on unregistered subtype, missing type field, or conflicting field`() {
    val factory = RuntimeTypeAdapterFactory.of(Shape::class.java, "type")
      .registerSubtype(Circle::class.java)
      .registerSubtype(ConflictingShape::class.java)
    val gson = GsonBuilder().registerTypeAdapterFactory(factory).create()

    assertThrows(JsonParseException::class.java) {
      gson.toJson(UnregisteredShape(), Shape::class.java)
    }

    assertThrows(JsonParseException::class.java) {
      gson.toJson(ConflictingShape("conflict"), Shape::class.java)
    }

    assertThrows(JsonParseException::class.java) {
      gson.fromJson("""{"radius": 3}""", Shape::class.java)
    }

    assertThrows(JsonParseException::class.java) {
      gson.fromJson("""{"type": "Unknown", "radius": 3}""", Shape::class.java)
    }
  }
}
