package io.micronaut.scala.processing

import jdk.jfr.Recording
import spock.lang.Specification
import spock.lang.TempDir

import java.nio.file.Path

/**
 * The benchmark's profile report, run with the ordinary tests: the benchmark itself runs only on
 * request, so a report that fails to format would otherwise surface only at the end of a
 * several-minute run.
 */
class ScalaCompilerBenchmarkProfileSpec extends Specification {

    @TempDir
    Path scratch

    void "a recording with no attributable samples still reports"() {
        given: 'a recording with no execution samples in it'
        Path jfr = scratch.resolve('empty.jfr')
        new Recording().withCloseable { recording ->
            recording.start()
            recording.stop()
            recording.dump(jfr)
        }

        when:
        String report = ScalaCompilerBenchmark.profile(jfr, 5)

        then: 'the share inside the plugin is zero rather than a format error'
        report.startsWith('Profile: 0 samples, 0 (0%) inside the plugin, 0 without a stack trace')
    }
}
