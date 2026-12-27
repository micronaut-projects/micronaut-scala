/*
 * Copyright 2017-2026 original authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package io.micronaut.scala.processing

import dotty.tools.tasty.TastyBuffer.Addr
import dotty.tools.tasty.{TastyFormat, TastyHeaderUnpickler, TastyReader}

import java.nio.charset.StandardCharsets.UTF_8
import scala.collection.mutable

/**
 * Reads the literals which the fields of a TASTy file are initialized with. The compiler keeps the
 * tree of a class it read from such a file only for its own purposes, and gives a field no more
 * than its type. The trees are therefore read here, in the format they are written in, which is
 * that of the versions of the compiler that read the class: a tag, by which there follow a number,
 * a tree, both, or as many bytes as the length says.
 *
 * @param bytes The content of the file
 */
private[processing] final class TastyLiterals(bytes: Array[Byte]):

  // Only literal strings are looked up, and those are names of this kind. The others, which are made
  // of several names, take their place in the numbering
  private val strings = mutable.ArrayBuffer.empty[Option[String]]

  private val trees: Option[TastyReader] =
    val reader = TastyReader(bytes)
    TastyHeaderUnpickler(reader).readFullHeader()
    val namesEnd = reader.readEnd()
    while reader.currentAddr != namesEnd do
      val tag = reader.readByte()
      val length = reader.readNat()
      val content = reader.readBytes(length)
      strings += Option.when(tag == TastyFormat.NameTags.UTF8)(String(content, UTF_8))
    var found: Option[TastyReader] = None
    while found.isEmpty && !reader.isAtEnd do
      val section = strings(reader.readNat())
      val end = reader.readEnd()
      if section.contains(TastyFormat.ASTsSection) then
        // Addresses count from the start of the section
        val start = reader.currentAddr.index
        found = Some(TastyReader(bytes, start, end.index, start))
      else reader.goto(end)
    found

  /**
   * The literal of a field.
   *
   * @param field Where the definition of the field is among the trees
   * @return The value, unless the field is initialized with something else
   */
  def at(field: Addr): Option[Object] =
    trees.flatMap { all =>
      val reader = all.subReader(all.startAddr, all.endAddr)
      reader.goto(field)
      if reader.readByte() != TastyFormat.VALDEF then None
      else
        val end = reader.readEnd()
        reader.readNat()
        skipTree(reader)
        if reader.currentAddr == end then None else literal(reader)
    }

  private def literal(reader: TastyReader): Option[Object] =
    reader.readByte() match
      case TastyFormat.TRUEconst => Some(java.lang.Boolean.TRUE)
      case TastyFormat.FALSEconst => Some(java.lang.Boolean.FALSE)
      case TastyFormat.BYTEconst => Some(Byte.box(reader.readInt().toByte))
      case TastyFormat.SHORTconst => Some(Short.box(reader.readInt().toShort))
      case TastyFormat.CHARconst => Some(Char.box(reader.readNat().toChar))
      case TastyFormat.INTconst => Some(Int.box(reader.readInt()))
      case TastyFormat.LONGconst => Some(Long.box(reader.readLongInt()))
      case TastyFormat.FLOATconst => Some(Float.box(java.lang.Float.intBitsToFloat(reader.readInt())))
      case TastyFormat.DOUBLEconst => Some(Double.box(java.lang.Double.longBitsToDouble(reader.readLongInt())))
      case TastyFormat.STRINGconst => strings(reader.readNat())
      case TastyFormat.SHAREDterm =>
        // The same tree as an earlier one: `val first, second = "both"`
        reader.goto(Addr(reader.readNat()))
        literal(reader)
      case _ => None

  private def skipTree(reader: TastyReader): Unit =
    val tag = reader.readByte()
    if tag >= TastyFormat.firstLengthTreeTag then reader.goto(reader.readEnd())
    else
      val withNumber = tag >= TastyFormat.firstNatTreeTag && tag < TastyFormat.firstASTTreeTag
      if withNumber || tag >= TastyFormat.firstNatASTTreeTag then reader.readNat()
      if tag >= TastyFormat.firstASTTreeTag then skipTree(reader)
