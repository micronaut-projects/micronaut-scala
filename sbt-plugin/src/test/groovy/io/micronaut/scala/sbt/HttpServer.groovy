package io.micronaut.scala.sbt

import groovy.transform.CompileStatic

/**
 * What a test knows about the server of an application that runs in another process: its port.
 */
@CompileStatic
class HttpServer {

    final int port

    HttpServer(int port = unusedPort()) {
        this.port = port
    }

    /** A port below those that the system gives to any program that asks for one before the application starts. */
    private static int unusedPort() {
        new Random().ints(20_000, 32_000).filter { !isListening(it) }.findFirst().asInt
    }

    /** What the server answers, or the reason why it does not. */
    String get(String path) {
        try {
            new URI("http://localhost:$port$path").toURL().text
        } catch (IOException e) {
            e.message
        }
    }

    boolean isListening() {
        isListening(port)
    }

    static boolean isListening(int port) {
        try {
            new Socket('localhost', port).close()
            true
        } catch (IOException ignored) {
            false
        }
    }
}
