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
package io.micronaut.scala.convert;

import io.micronaut.core.annotation.Internal;
import io.micronaut.core.type.TypeInformationProvider;

/**
 * Makes {@link io.micronaut.core.type.Argument#isWrapperType()} return true for {@code Option}, as
 * it does for {@link java.util.Optional}.
 *
 * <p>Core gives a controller argument of a wrapper type the empty value of the type when the
 * request has none for it, which is {@code None} here.</p>
 */
@Internal
public final class ScalaTypeInformationProvider implements TypeInformationProvider {

    @Override
    public boolean isWrapperType(Class<?> type) {
        return type == scala.Option.class;
    }
}
