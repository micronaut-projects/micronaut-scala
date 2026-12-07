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
package io.micronaut.scala.processing.visitor;

import java.util.Collections;
import java.util.List;

/**
 * Reduced Scala/classpath package model used by {@link ScalaPackageElement}.
 *
 * @param name The package name
 * @param annotations The annotations declared on the package
 * @param nativeType The native compiler object
 */
public record ScalaPackageData(
    String name,
    List<ScalaAnnotationData> annotations,
    Object nativeType
) implements ScalaAnnotatedElementData {

    public ScalaPackageData {
        annotations = annotations == null ? Collections.emptyList() : List.copyOf(annotations);
    }
}
