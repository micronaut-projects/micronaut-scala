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

import java.lang.annotation.Repeatable;
import java.lang.annotation.Retention;

import static java.lang.annotation.RetentionPolicy.RUNTIME;

/**
 * Types nested in a nested type.
 */
public final class ExternalNesting {

    private ExternalNesting() {
    }

    /**
     * The first level.
     */
    public static class Middle {

        /**
         * The second level.
         */
        public static class Inner {

            /**
             * The third level.
             */
            public static class Deepest {
            }
        }
    }

    /**
     * A container which has the annotation it repeats nested in it.
     */
    @Retention(RUNTIME)
    public @interface Marks {
        Mark[] value();

        /**
         * The repeated annotation.
         */
        @Retention(RUNTIME)
        @Repeatable(Marks.class)
        @interface Mark {
            String value();
        }
    }
}
