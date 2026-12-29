package io.micronaut.scala.sbt

import groovy.transform.CompileStatic

import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/**
 * A copy of one of the applications in {@code src/test/sbt}, built by a real sbt.
 */
@CompileStatic
class Sbt implements Closeable {

    static final List<String> VERSIONS = launchers().keySet().toList()

    private static final Path WORK = Path.of(System.getProperty('sbt.work'))
    private static final int TIMEOUT_MINUTES = 15

    final Path directory
    private final String version
    private final Map<String, String> environment
    private Process session
    final StringBuffer output = new StringBuffer()
    private Thread reader
    private final Set<ProcessHandle> programs = ConcurrentHashMap.newKeySet()

    /**
     * @param application The name of the application to copy
     * @param version The version of sbt
     * @param environment Environment variables for sbt
     */
    Sbt(String application, String version = VERSIONS.last(), Map<String, String> environment = [:]) {
        this.version = version
        this.environment = environment
        Files.createDirectories(WORK)
        directory = Files.createTempDirectory(WORK, "$application-").toRealPath()
        Path source = Path.of(System.getProperty('sbt.applications'), application)
        Files.walk(source).withCloseable { paths ->
            paths.filter { Files.isRegularFile(it) }.forEach { file ->
                Path target = directory.resolve(source.relativize(file).toString())
                Files.createDirectories(target.parent)
                Files.copy(file, target)
            }
        }
        write('project/build.properties', "sbt.version=$version\n")
    }

    /**
     * Runs sbt to its end.
     *
     * @param commands The commands
     * @return The status and output
     */
    Result run(String... commands) {
        Process process = start(commands.toList())
        process.outputStream.close()
        StringBuilder text = new StringBuilder()
        Thread reader = Thread.start { process.inputReader().eachLine { text.append(it).append('\n') } }
        long deadline = System.nanoTime() + TimeUnit.MINUTES.toNanos(TIMEOUT_MINUTES)
        while (!process.waitFor(100, TimeUnit.MILLISECONDS)) {
            process.descendants().forEach { programs.add(it) }
            if (System.nanoTime() > deadline) {
                process.destroyForcibly()
            }
        }
        reader.join()
        println(text)
        new Result(process.waitFor(), text.toString())
    }

    /**
     * Starts sbt and leaves it running, with a first command that waits for the user.
     */
    void open(String... commands) {
        session = start(commands.toList())
        reader = Thread.start {
            session.inputReader().eachLine {
                println(it)
                output.append(it).append('\n')
            }
        }
    }

    /**
     * Waits until the sbt that is running prints something.
     *
     * @param text What to wait for
     * @param from Where in the output to start looking
     * @return The position after the text
     */
    int waitFor(String text, int from = 0) {
        long deadline = System.nanoTime() + TimeUnit.MINUTES.toNanos(3)
        while (System.nanoTime() < deadline) {
            int found = output.indexOf(text, from)
            if (found >= 0) {
                return found + text.length()
            }
            if (!session.alive) {
                break
            }
            Thread.sleep(100)
        }
        throw new AssertionError("sbt did not print '$text' after position $from of:\n$output" as Object)
    }

    /** What the runs of sbt started and left running. */
    List<ProcessHandle> getLeftRunning() {
        programs.findAll { it.alive }.toList()
    }

    int position() {
        output.length()
    }

    /** Presses keys on the terminal of the sbt that is running. */
    void type(String keys) {
        session.outputStream.write(keys.bytes)
        session.outputStream.flush()
    }

    /** Waits for the sbt that is running to exit. */
    int waitForExit() {
        assert session.waitFor(2, TimeUnit.MINUTES): 'sbt did not exit'
        reader.join()
        session.exitValue()
    }

    /** Kills the sbt that is running, without giving it a chance to stop what it started. */
    void kill() {
        session.destroyForcibly().waitFor()
    }

    Path file(String path) {
        directory.resolve(path)
    }

    void write(String path, String text) {
        Files.createDirectories(file(path).parent)
        Files.writeString(file(path), text)
    }

    void replace(String path, String text, String replacement) {
        String before = Files.readString(file(path))
        assert before.contains(text)
        Files.writeString(file(path), before.replace(text, replacement))
    }

    /** Enables more plugins for the application's project. */
    void enable(String plugins) {
        replace('build.sbt', 'enablePlugins(MicronautPlugin)', "enablePlugins(MicronautPlugin, $plugins)")
    }

    void move(String from, String to) {
        Files.createDirectories(file(to).parent)
        Files.move(file(from), file(to))
    }

    /** Finds a file that the build made. */
    Path output(String path) {
        Files.walk(file('target')).withCloseable { paths ->
            paths.filter { it.endsWith(path) && Files.isRegularFile(it) }.findFirst()
                .orElseThrow { new AssertionError("The build made no $path" as Object) }
        }
    }

    /** Adds settings to the application's project. */
    void settings(String text) {
        write('settings.sbt', text)
    }

    @Override
    void close() {
        List<ProcessHandle> children = leftRunning
        children.each { it.destroy() }
        if (session?.alive) {
            // They notice that sbt is gone.
            children.addAll(session.descendants().toList())
            session.destroy()
            if (!session.waitFor(30, TimeUnit.SECONDS)) {
                session.destroyForcibly()
            }
        }
        // A Test Resources server that is killed leaves its containers.
        children.each {
            try {
                it.onExit().get(30, TimeUnit.SECONDS)
            } catch (TimeoutException ignored) {
                it.destroyForcibly()
            }
        }
        directory.toFile().deleteDir()
    }

    private Process start(List<String> commands) {
        Path repositories = directory.resolve('project/repositories')
        Files.writeString(repositories, """\
            [repositories]
              local-test: ${repository()}
              central: ${System.getProperty('maven.central')}
            """.stripIndent())
        // The directories of sbt itself are shared by the tests, but not with the user who runs them.
        Path home = Files.createDirectories(WORK.resolve('home'))
        List<String> command = [
            Path.of(System.getProperty('java.home'), 'bin', 'java').toString(),
            '-Xmx1500m',
            "-Dsbt.global.base=${home.resolve('global')}".toString(),
            "-Dsbt.boot.directory=${home.resolve('boot')}".toString(),
            "-Dsbt.global.localcache=${directory.resolve('target/cache')}".toString(),
            '-Dsbt.override.build.repos=true',
            "-Dsbt.repository.config=$repositories".toString(),
            '-Dsbt.server.autostart=false',
            '-Dsbt.color=false',
            '-Dsbt.supershell=false',
            "-Dmicronaut.scala.version=${System.getProperty('micronaut.scala.version')}".toString(),
            '-jar', launchers()[version]
        ] + commands
        ProcessBuilder builder = new ProcessBuilder(command).directory(directory.toFile()).redirectErrorStream(true)
        builder.environment().putAll(environment)
        // for sbt and every JVM that it starts
        String options = System.getProperty('sbt.java.options')
        if (options != null) {
            builder.environment().merge('JAVA_TOOL_OPTIONS', "\"$options\"".toString()) { before, added -> "$before $added".toString() }
        }
        builder.start()
    }

    /** The repository with the artifacts of this build, and with something that stands for the Micronaut platform. */
    private static String repository() {
        Path repository = Path.of(System.getProperty('micronaut.scala.repository'))
        Path platform = repository.resolve('io/micronaut/platform/micronaut-platform/0-test/micronaut-platform-0-test.pom')
        Files.createDirectories(platform.parent)
        Files.writeString(platform, Sbt.getResource('platform.pom').text)
        repository.toUri().toString()
    }

    private static Map<String, String> launchers() {
        System.getProperty('sbt.launchers').split(File.pathSeparator).toList().collectEntries { String jar ->
            [(new File(jar).name - 'sbt-launch-' - '.jar'): jar]
        } as Map<String, String>
    }

    static record Result(int status, String output) {
    }
}
