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

/**
 * A Java enum whose constructor parameters are annotated. Its descriptor leads with the two
 * parameters javac adds to every enum constructor -- the constant's name and ordinal -- which
 * its {@code Signature} and its annotation attributes leave out. The no-argument constructor's
 * descriptor is therefore {@code (String, int)}, the same as the written parameters of the
 * other one.
 */
public enum ExternalAnnotatedLevel {

    LOW("low", 1),
    UNSET;

    private final String label;

    ExternalAnnotatedLevel() {
        this(null, 0);
    }

    ExternalAnnotatedLevel(@jakarta.annotation.Nullable String label, @ExternalTagged(weight = 3) int rank) {
        this.label = label + rank;
    }

    /** @return The label */
    public String label() {
        return label;
    }
}
