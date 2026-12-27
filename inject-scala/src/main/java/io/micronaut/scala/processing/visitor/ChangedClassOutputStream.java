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

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;

/**
 * Writes a generated class unless its file has the same content already. A visitor of the whole
 * module writes again what it writes for the classes an incremental build does not compile. The
 * build takes a file which is newer than it knows for a changed one, and would compile the source
 * it belongs to in the next build.
 */
final class ChangedClassOutputStream extends ByteArrayOutputStream {

    private final Path file;
    private final Output output;
    private boolean closed;

    ChangedClassOutputStream(Path file, Output output) {
        this.file = file;
        this.output = output;
    }

    @Override
    public void close() throws IOException {
        if (closed) {
            return;
        }
        closed = true;
        byte[] content = toByteArray();
        if (Files.isRegularFile(file) && Arrays.equals(Files.readAllBytes(file), content)) {
            return;
        }
        try (OutputStream outputStream = output.open()) {
            outputStream.write(content);
        }
    }

    /**
     * Opens the file for writing.
     */
    @FunctionalInterface
    interface Output {

        OutputStream open() throws IOException;
    }
}
