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
package io.micronaut.scala.annotation;

import io.micronaut.core.annotation.Internal;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Says that a type argument reported as {@link Void} was written as {@code scala.Unit}.
 *
 * <p>Core treats a result of {@code Void} as one without a value, which is what {@code Unit}
 * means, so the compiler plugin reports the {@code Unit} of a {@code Future[Unit]} as that. The
 * value differs, though: {@code ()} for the one and {@code null} for the other. The compiler
 * plugin adds this annotation for the code that has to produce it. It is not meant to be
 * written.</p>
 *
 * @since 1.0.0
 */
@Internal
@Documented
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.TYPE_USE)
public @interface ScalaUnit {
}
