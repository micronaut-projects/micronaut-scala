package io.micronaut.scala.sbt

import groovy.transform.CompileStatic
import groovy.transform.stc.ClosureParams
import groovy.transform.stc.SimpleType

/**
 * The Docker command line client.
 */
@CompileStatic
class Docker {

    static final boolean AVAILABLE = available()

    /**
     * Runs an image whose application listens on port 8080 until the test is done with it.
     */
    static <T> T withContainer(String image, @ClosureParams(value = SimpleType, options = 'io.micronaut.scala.sbt.HttpServer') Closure<T> test) {
        String container = run('run', '--detach', '--publish', '127.0.0.1::8080', image)
        try {
            test(new HttpServer(run('port', container, '8080').readLines().first().split(':').last() as int))
        } catch (Throwable e) {
            println(run('logs', container))
            throw e
        } finally {
            run('rm', '--force', '--volumes', container)
            run('rmi', '--force', image)
        }
    }

    static String run(String... arguments) {
        Process process = new ProcessBuilder(['docker'] + arguments.toList()).redirectErrorStream(true).start()
        process.outputStream.close()
        String output = process.inputReader().text.trim()
        if (process.waitFor() != 0) {
            throw new IOException("docker ${arguments.join(' ')} failed: $output")
        }
        output
    }

    private static boolean available() {
        try {
            run('version')
            true
        } catch (IOException ignored) {
            false
        }
    }
}
