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
package io.micronaut.scala.processing.fixtures;

import java.lang.classfile.AttributeMapper;
import java.lang.classfile.AttributedElement;
import java.lang.classfile.BufWriter;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassReader;
import java.lang.classfile.CustomAttribute;
import java.lang.classfile.attribute.MethodParameterInfo;
import java.lang.classfile.attribute.MethodParametersAttribute;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDescs;
import java.lang.constant.MethodTypeDesc;
import java.util.List;
import java.util.Optional;

/**
 * Class files a compiler may write but javac does not.
 */
public final class ClassFiles {

    private static final MethodTypeDesc TWO_STRINGS =
        MethodTypeDesc.of(ConstantDescs.CD_void, ConstantDescs.CD_String, ConstantDescs.CD_String);

    private ClassFiles() {
    }

    /**
     * A class with a private static method {@code hide(String, String)}, of which only the first
     * parameter has a name.
     *
     * @param name the name of the class
     * @return the class file
     */
    public static byte[] partlyNamed(String name) {
        return ClassFile.of().build(ClassDesc.of(name), type -> type.withMethod(
            "hide", TWO_STRINGS, ClassFile.ACC_PRIVATE | ClassFile.ACC_STATIC, method -> method
                .with(MethodParametersAttribute.of(List.of(
                    MethodParameterInfo.ofParameter(Optional.of("name"), 0),
                    MethodParameterInfo.ofParameter(Optional.empty(), 0))))
                .withCode(code -> code.return_())));
    }

    /**
     * A class with a static method {@code split(String, String)}, whose parameters {@code first}
     * and {@code second} are in a variable table each.
     *
     * @param name the name of the class
     * @return the class file
     */
    public static byte[] splitVariables(String name) {
        return ClassFile.of().build(ClassDesc.of(name), type -> type.withMethodBody(
            "split", TWO_STRINGS, ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC, code -> code
                .with(new Variable("first", 0))
                .with(new Variable("second", 1))
                .return_()));
    }

    /** A {@code LocalVariableTable} with one variable, a string which spans a method of one instruction. */
    private static final class Variable extends CustomAttribute<Variable> {

        private final String name;
        private final int slot;

        private Variable(String name, int slot) {
            super(new Mapper());
            this.name = name;
            this.slot = slot;
        }
    }

    private static final class Mapper implements AttributeMapper<Variable> {

        @Override
        public String name() {
            return "LocalVariableTable";
        }

        @Override
        public Variable readAttribute(AttributedElement enclosing, ClassReader reader, int position) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void writeAttribute(BufWriter buffer, Variable variable) {
            buffer.writeIndex(buffer.constantPool().utf8Entry(name()));
            buffer.writeInt(12);
            buffer.writeU2(1);
            buffer.writeU2(0);
            buffer.writeU2(1);
            buffer.writeIndex(buffer.constantPool().utf8Entry(variable.name));
            buffer.writeIndex(buffer.constantPool().utf8Entry("Ljava/lang/String;"));
            buffer.writeU2(variable.slot);
        }

        @Override
        public boolean allowMultiple() {
            return true;
        }

        @Override
        public AttributeStability stability() {
            return AttributeStability.UNKNOWN;
        }
    }
}
