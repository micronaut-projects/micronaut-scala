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
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.util.Arrays;
import java.util.Optional;

import org.jspecify.annotations.Nullable;

/**
 * Starts a program that other processes can find by a file for as long as it runs.
 *
 * <p>The program writes its process id to the file and keeps the file locked. The system gives the lock up when the
 * process ends, however it ends, and only then can the id go to another process. So an id counts while the file is
 * locked, and not otherwise.</p>
 *
 * <p>Until then the file has a text that whoever starts the program chose for this one start. The program only runs
 * if it finds that text, so it does not start after someone looked for it in vain.</p>
 *
 * <p>This class is written to a directory of its own and put on the classpath of the program, so running it needs
 * nothing but the JDK.</p>
 */
public final class RegisteredProcess {

    // Behind the process id: Windows does not let others read what is locked.
    private static final long LOCKED = 1024;

    // Between locking the file and writing the process id, a program does nothing else.
    private static final Duration ID_TIMEOUT = Duration.ofSeconds(10);

    // A channel that nothing refers to is closed, and gives up its lock.
    private static @Nullable FileChannel registration;

    private RegisteredProcess() {
    }

    /**
     * Starts the program.
     *
     * @param args The file, the text that it has for this start, the main class of the program, and the arguments of
     * the program
     * @throws Throwable What the program throws
     */
    public static void main(String[] args) throws Throwable {
        var file = Path.of(args[0]);
        var channel = FileChannel.open(file, StandardOpenOption.READ, StandardOpenOption.WRITE);
        lock(file, args[1], channel);
        registration = channel;
        channel.truncate(0);
        channel.write(ByteBuffer.wrap(Long.toString(ProcessHandle.current().pid()).getBytes(StandardCharsets.UTF_8)), 0);
        var main = Class.forName(args[2]).getMethod("main", String[].class);
        try {
            main.invoke(null, (Object) Arrays.copyOfRange(args, 3, args.length));
        } catch (InvocationTargetException e) {
            throw e.getCause();
        }
    }

    /** Locks the file for a start, or closes the channel if the file is not there for this start. */
    static void lock(Path file, String start, FileChannel channel) throws IOException {
        // before the file is locked too, because it can be there for a later start
        if (!isFor(start, channel) || channel.tryLock(LOCKED, 1, false) == null || !isFor(start, channel)) {
            channel.close();
            throw new IllegalStateException("This start was cancelled, or another process is registered in " + file);
        }
    }

    /** Reads through the channel: on Unix, a process loses its lock when it closes the file, however it opened it. */
    private static boolean isFor(String start, FileChannel channel) throws IOException {
        var expected = ByteBuffer.wrap(start.getBytes(StandardCharsets.UTF_8));
        var text = ByteBuffer.allocate(expected.capacity() + 1);
        channel.read(text, 0);
        return text.flip().equals(expected);
    }

    /**
     * Finds the program that is registered in a file. If there is none, one that was started and is not registered yet
     * will not run. So nobody may look for a program while someone else starts it, or looks for it too.
     *
     * @param file The file
     * @return The process of the program, if it runs
     * @throws IOException If the file cannot be read or written, or a program has locked it and does not write its id
     * @throws InterruptedException If the thread is interrupted
     */
    public static Optional<ProcessHandle> find(Path file) throws IOException, InterruptedException {
        return find(file, ID_TIMEOUT);
    }

    static Optional<ProcessHandle> find(Path file, Duration timeout) throws IOException, InterruptedException {
        var start = System.nanoTime();
        while (Files.exists(file) && isRegistered(file)) {
            String id;
            try {
                id = Files.readString(file);
            } catch (NoSuchFileException _) {
                return Optional.empty();
            }
            if (!id.isEmpty() && id.chars().allMatch(Character::isDigit)) {
                var process = ProcessHandle.of(Long.parseLong(id));
                // The program may have ended meanwhile, and another process may have its id.
                return isRegistered(file) ? process : Optional.empty();
            }
            if (System.nanoTime() - start > timeout.toNanos()) {
                throw new IOException("A program has locked " + file + " and does not write its process id there."
                    + " It seems to hang. End it, and try again");
            }
            // It has the lock, and writes its id next.
            Thread.sleep(10);
        }
        return Optional.empty();
    }

    private static boolean isRegistered(Path file) throws IOException {
        try (var channel = FileChannel.open(file, StandardOpenOption.WRITE)) {
            if (channel.tryLock(LOCKED, 1, false) == null) {
                return true;
            }
            channel.truncate(0);
            return false;
        } catch (NoSuchFileException _) {
            return false;
        }
    }
}
