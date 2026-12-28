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

import java.lang.reflect.InvocationTargetException;
import java.util.Arrays;
import java.util.Optional;

/**
 * Starts a program and stops it once the process that owns it is gone.
 *
 * <p>sbt stops the programs it started when it exits, but it cannot do so when it is killed. An application that keeps
 * running then holds on to its port, and a Test Resources server to its containers. This class is written to a
 * directory of its own and put on the classpath of the program, so it depends on nothing but the JDK.</p>
 */
public final class OwnedProcess {

    private OwnedProcess() {
    }

    /**
     * Starts the program.
     *
     * @param args The process id of the owner, the main class of the program, and the arguments of the program
     * @throws Throwable What the program throws
     */
    public static void main(String[] args) throws Throwable {
        Optional<ProcessHandle> owner = ProcessHandle.of(Long.parseLong(args[0]));
        if (owner.isEmpty()) {
            return;
        }
        // on a thread of its own: exiting runs the shutdown hooks of the program
        var unused = owner.get().onExit().thenRunAsync(() -> System.exit(1));
        var main = Class.forName(args[1]).getMethod("main", String[].class);
        try {
            main.invoke(null, (Object) Arrays.copyOfRange(args, 2, args.length));
        } catch (InvocationTargetException e) {
            throw e.getCause();
        }
    }
}
