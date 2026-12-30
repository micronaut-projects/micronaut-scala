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
package io.micronaut.scala.sbt.process;

import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassTransform;
import java.lang.classfile.attribute.UnknownAttribute;

/**
 * Removes what ties a class file to its TASTy file.
 *
 * <p>Written in Java because the Scala compiler does not read the class file API of the JDK.</p>
 */
public final class ClassFiles {

    private static final String TASTY = "TASTY";

    private ClassFiles() {
    }

    /**
     * Removes the identifier of the TASTy file, which changes with every edit of the source, from a class file.
     *
     * @param contents The class file
     * @return The class file without the identifier
     */
    public static byte[] withoutTasty(byte[] contents) {
        ClassFile classFile = ClassFile.of();
        return classFile.transformClass(classFile.parse(contents), ClassTransform.dropping(element ->
            element instanceof UnknownAttribute attribute && attribute.attributeName().equalsString(TASTY)));
    }
}
