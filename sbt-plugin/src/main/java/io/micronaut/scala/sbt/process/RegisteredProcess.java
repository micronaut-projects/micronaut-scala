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

import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Arrays;
import java.util.Optional;

import org.jspecify.annotations.Nullable;

/**
 * Starts a program that other processes can find by a file for as long as it runs.
 *
 * <p>The program writes its process id to the file and keeps the file locked. The system gives the lock up when the
 * process ends, however it ends, and only then can the id go to another process. So an id counts while the file is
 * locked, and not otherwise. This class is written to a directory of its own and put on the classpath of the program,
 * so running it needs nothing but the JDK.</p>
 */
public final class RegisteredProcess {

    // Behind the process id: Windows does not let others read what is locked.
    private static final long LOCKED = 1024;

    // A channel that nothing refers to is closed, and gives up its lock.
    private static @Nullable FileChannel registration;

    private RegisteredProcess() {
    }

    /**
     * Starts the program.
     *
     * @param args The file, the main class of the program, and the arguments of the program
     * @throws Throwable What the program throws
     */
    public static void main(String[] args) throws Throwable {
        var file = Path.of(args[0]);
        var channel = FileChannel.open(file, StandardOpenOption.CREATE, StandardOpenOption.WRITE);
        if (channel.tryLock(LOCKED, 1, false) == null) {
            throw new IllegalStateException("Another process is registered in " + file);
        }
        registration = channel;
        channel.truncate(0);
        channel.write(ByteBuffer.wrap(Long.toString(ProcessHandle.current().pid()).getBytes(StandardCharsets.UTF_8)));
        var main = Class.forName(args[1]).getMethod("main", String[].class);
        try {
            main.invoke(null, (Object) Arrays.copyOfRange(args, 2, args.length));
        } catch (InvocationTargetException e) {
            throw e.getCause();
        }
    }

    /**
     * Finds the program that is registered in a file. No other process may look into the same file meanwhile.
     *
     * @param file The file
     * @return The process of the program, if it runs
     * @throws IOException If the file cannot be read
     */
    public static Optional<ProcessHandle> find(Path file) throws IOException {
        if (!Files.exists(file)) {
            return Optional.empty();
        }
        try (var channel = FileChannel.open(file, StandardOpenOption.WRITE)) {
            if (channel.tryLock(LOCKED, 1, false) != null) {
                return Optional.empty();
            }
            var id = Files.readString(file);
            // empty for an instant, when the program has just started
            return id.isEmpty() ? Optional.empty() : ProcessHandle.of(Long.parseLong(id));
        }
    }
}
