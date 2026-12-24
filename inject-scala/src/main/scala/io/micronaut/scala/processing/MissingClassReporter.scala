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

import dotty.tools.dotc.core.Contexts.Context
import dotty.tools.dotc.reporting.BadSymbolicReference
import dotty.tools.dotc.reporting.Diagnostic
import dotty.tools.dotc.reporting.Reporter

/**
 * The reporter the plugin reads classes with. It passes on everything but the compiler's
 * complaint that a class is missing.
 *
 * A library usually refers to classes the compile classpath does not have, those of its
 * optional dependencies. The compiler has a stub for each, and reports an error when something
 * asks what is in it, if only for the signature of a method that has it as a parameter. The
 * source being compiled has been typed by now and what it needs has been reported. A visitor
 * reads more than that: the converter an annotation names, the parameters of its constructor
 * and what those implement. As in Java, a missing class is then a type with a name and nothing
 * else.
 */
private[processing] final class MissingClassReporter(outer: Reporter) extends Reporter:

  override def report(diagnostic: Diagnostic)(using Context): Unit =
    if !diagnostic.msg.isInstanceOf[BadSymbolicReference] then outer.report(diagnostic)

  override def doReport(diagnostic: Diagnostic)(using Context): Unit = outer.doReport(diagnostic)

  override def errorCount: Int = outer.errorCount

  override def warningCount: Int = outer.warningCount

  override def hasErrors: Boolean = outer.hasErrors

  override def hasWarnings: Boolean = outer.hasWarnings
