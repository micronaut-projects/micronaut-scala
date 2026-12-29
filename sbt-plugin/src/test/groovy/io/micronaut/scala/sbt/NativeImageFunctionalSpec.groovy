package io.micronaut.scala.sbt

import spock.lang.AutoCleanup
import spock.lang.IgnoreIf
import spock.lang.Specification

import java.nio.file.Files
import java.nio.file.Path
import java.util.jar.JarFile
import java.util.jar.JarOutputStream
import java.util.jar.Manifest

/**
 * What the plugin passes to {@code native-image}, and to Docker, with a script in the place of each. So these tests need
 * neither. The ones that build executables are in {@link NativeImageNativeSpec} and {@link ContainerNativeImageNativeSpec}.
 */
@IgnoreIf({ os.windows })
class NativeImageFunctionalSpec extends Specification {

    @AutoCleanup
    Sbt sbt = new Sbt('application')

    void "native-image gets the runtime classpath and the metadata of its libraries"() {
        given:
        script('native-image', "printf '%s\\n' \"\$@\" > '${sbt.file('native-image.txt')}'")
        sbt.enable('NativeImagePlugin')
        sbt.settings("nativeImageCommand := Seq(\"${sbt.file('native-image')}\")")
        sbt.replace('build.sbt', 'lazy val root = (project in file("."))', '''\
            lazy val pages = project.settings(scalaVersion := "3.9.0")

            lazy val root = (project in file("."))
              .dependsOn(pages)'''.stripIndent())
        sbt.write('pages/src/main/resources/public/start page.html', '<h1>Hello</h1>')

        when:
        def result = sbt.run('nativeImage')
        def arguments = Files.readAllLines(sbt.file('native-image.txt'))

        then:
        result.status() == 0
        result.output().contains('The compile configuration is valid')
        arguments.containsAll('--no-fallback', '-H:+SharedArenaSupport')
        classpath(arguments).any { it.toString().contains('logback-classic') }
        classpath(arguments).every { it == it.toRealPath() }

        and:
        replacesMetadataOf(arguments, 'netty-buffer')
        def directories = metadata(arguments).collect { Path.of(it) }
        directories.any { it.toString().contains('logback-classic') }
        directories.init().every { hasMetadata(it) }

        and: 'an executable only has the resources that something names'
        resources(directories.last()) == ['application.properties', 'logback.xml', 'public/start page.html']

        when: 'a JAR is a link to the cache of sbt, as on Linux'
        def name = classpath(arguments)*.fileName.find { it.toString().startsWith('pages_') }
        def jar = sbt.output("pages/$name")
        if (!Files.isSymbolicLink(jar)) {
            def cached = sbt.file('target/sha256-pages')
            Files.move(jar, cached)
            Files.createSymbolicLink(jar, cached)
        }

        and: 'another one is a link to a JAR with another name'
        def library = sbt.file('target/library.jar')
        new JarOutputStream(Files.newOutputStream(library), new Manifest()).close()
        Files.createSymbolicLink(Files.createDirectory(sbt.file('lib')).resolve('library-1.0.jar'), library)

        and:
        Files.delete(sbt.file('src/main/resources/logback.xml'))
        Files.delete(sbt.file('native-image.txt'))
        sbt.write('src/main/resources/application-prod.yml', 'greeting: Hello')
        def next = sbt.run('nativeImage')
        def nextArguments = Files.readAllLines(sbt.file('native-image.txt'))
        def names = classpath(nextArguments)*.fileName*.toString()

        then:
        next.status() == 0
        resources(Path.of(metadata(nextArguments).last())) ==
            ['application-prod.yml', 'application.properties', 'public/start page.html']

        and: 'the names stay, because the metadata of a library applies to a JAR with its name'
        Files.isSymbolicLink(jar)
        names.count(name.toString()) == 1
        names.count('library-1.0.jar') == 1
        !names.contains('library.jar')
        classpath(nextArguments).every { it == it.toRealPath() }
    }

    void "a container builds the executable, and the image has nothing but that"() {
        given:
        script('docker', """\
            [ "\$1" = run ] || exit 1
            for argument in "\$@"; do
              echo "\$argument" >> '${sbt.file('docker.txt')}'
              case "\$argument" in *:/opt/graalvm) echo native > "\${argument%%:*}/application";; esac
            done
            """.stripIndent())
        sbt.enable('JavaAppPackaging, GraalVMNativeImagePlugin')
        sbt.settings("""\
            dockerExecCommand := Seq("${sbt.file('docker')}")

            dockerApiVersion := Some(com.typesafe.sbt.packager.docker.DockerApiVersion(1, 40))
            """.stripIndent())

        when:
        def jvm = sbt.run('Docker / stage')
        def jvmImage = dockerfile()
        def jvmFiles = imageFiles()

        then: 'the native executable is not built unless the build asks for it'
        jvm.status() == 0
        jvmImage.contains('FROM eclipse-temurin:25-jre')
        jvmImage.contains('EXPOSE 8080')
        jvmFiles.any { it.toString().endsWith('.jar') }
        !Files.exists(sbt.file('docker.txt'))

        when:
        Files.writeString(sbt.file('settings.sbt'), Files.readString(sbt.file('settings.sbt')) + '\nmicronautDockerNative := true\n')
        def result = sbt.run('Docker / stage')
        def image = dockerfile()
        def files = imageFiles()

        then:
        result.status() == 0
        result.output().contains('The compile configuration is valid')
        image.contains('FROM cgr.dev/chainguard/wolfi-base:latest')
        image.contains('USER 65532')
        image.contains('ENTRYPOINT ["/opt/docker/bin/application"]')
        !image.contains('eclipse-temurin')
        files.size() == 1
        files.first().endsWith('opt/docker/bin/application')
        Files.readString(files.first()) == 'native\n'

        when:
        def arguments = Files.readAllLines(sbt.file('docker.txt'))
        def options = sbt.output('graalvm-native-image/micronaut-metadata.args')
        def fromFile = Files.readAllLines(options).collect { it[1..-2].replace('\\\\', '\\') }

        then:
        arguments.contains('ghcr.io/graalvm/native-image-community:25')
        arguments.containsAll('--no-fallback', '-H:+SharedArenaSupport', '@micronaut-metadata.args')
        replacesMetadataOf(fromFile, 'netty-buffer')
        def directories = metadata(fromFile).collect { options.resolveSibling(it) }
        directories.size() > 2
        directories.init().every { hasMetadata(it) }
        resources(directories.last()) == ['application.properties', 'logback.xml']
    }

    void "native-image uses the AOT-optimised JAR and its resources when AOT is enabled"() {
        given:
        script('native-image', "printf '%s\\n' \"\$@\" > '${sbt.file('native-image.txt')}'")
        sbt.enable('NativeImagePlugin')
        sbt.settings("""\
            nativeImageCommand := Seq("${sbt.file('native-image')}")
            micronautAotEnabled := true
            micronautAotSettings += "logback.xml.to.java.enabled" -> "true"
            """.stripIndent())

        when:
        def result = sbt.run('nativeImage')
        def arguments = Files.readAllLines(sbt.file('native-image.txt'))
        def applicationJar = classpath(arguments).find { it.fileName.toString().startsWith('application_') }

        then:
        result.status() == 0
        result.output().contains('Optimising the application for the native runtime')
        applicationJar != null
        new JarFile(applicationJar.toFile()).withCloseable { jar ->
            assert jar.getEntry('io/micronaut/aot/generated/AOTApplicationContextConfigurer.class') != null
            assert jar.getEntry('logback.xml') == null
            true
        }
        def included = resources(Path.of(metadata(arguments).last()))
        included.contains('application.properties')
        !included.contains('logback.xml')
    }

    void "container image plugins optimise for jit unless micronautDockerNative is enabled"() {
        given:
        script('docker', """\
            [ "\$1" = run ] || exit 1
            for argument in "\$@"; do
              echo "\$argument" >> '${sbt.file('docker.txt')}'
              case "\$argument" in *:/opt/graalvm) echo native > "\${argument%%:*}/application";; esac
            done
            """.stripIndent())
        sbt.enable('JavaAppPackaging, GraalVMNativeImagePlugin')
        sbt.settings("""\
            dockerExecCommand := Seq("${sbt.file('docker')}")
            dockerApiVersion := Some(com.typesafe.sbt.packager.docker.DockerApiVersion(1, 40))
            micronautAotEnabled := true
            micronautAotSettings += "logback.xml.to.java.enabled" -> "true"
            """.stripIndent())

        when:
        def jvm = sbt.run('Docker / stage')

        then:
        jvm.status() == 0
        jvm.output().contains('Optimising the application for the jit runtime')
        !jvm.output().contains('Optimising the application for the native runtime')

        when:
        Files.writeString(sbt.file('settings.sbt'), Files.readString(sbt.file('settings.sbt')) + '\nmicronautDockerNative := true\n')
        def nativeResult = sbt.run('Docker / stage')
        def options = sbt.output('graalvm-native-image/micronaut-metadata.args')
        def fromFile = Files.readAllLines(options).collect { it[1..-2].replace('\\\\', '\\') }
        def included = resources(options.resolveSibling(metadata(fromFile).last()))

        then:
        nativeResult.status() == 0
        nativeResult.output().contains('Optimising the application for the native runtime')
        included.contains('application.properties')
        !included.contains('logback.xml')
    }

    private void script(String name, String text) {
        sbt.write(name, "#!/bin/sh\n$text\n")
        assert sbt.file(name).toFile().setExecutable(true)
    }

    private String dockerfile() {
        Files.readString(sbt.output('docker/stage/Dockerfile'))
    }

    private List<Path> imageFiles() {
        def dockerfile = sbt.output('docker/stage/Dockerfile')
        Files.walk(dockerfile.parent).withCloseable { files ->
            files.filter { Files.isRegularFile(it) && it != dockerfile }.toList()
        }
    }

    /** The JAR that the arguments name lists the libraries in its manifest. */
    private static List<Path> classpath(List<String> arguments) {
        def jar = arguments[arguments.findIndexOf { it in ['-cp', '--class-path'] } + 1]
        def entries = new JarFile(jar).withCloseable { it.manifest.mainAttributes.getValue('Class-Path') }
        entries.split(' ').collect { Path.of(URI.create("file:$it")) }
    }

    private static boolean replacesMetadataOf(List<String> arguments, String library) {
        arguments.findIndexValues { it == '--exclude-config' }.any { index ->
            def pattern = arguments[index.intValue() + 1]
            "/libraries/$library-4.2.0.Final.jar" ==~ pattern &&
                "C:\\libraries\\$library-4.2.0.Final.jar" ==~ pattern &&
                "$library-4.2.0.Final.jar" ==~ pattern &&
                !("/libraries/other-$library-4.2.0.Final.jar" ==~ pattern)
        }
    }

    private static List<String> metadata(List<String> arguments) {
        def option = '-H:ConfigurationFileDirectories='
        (arguments.find { it.startsWith(option) } - option).split(',').toList()
    }

    private static boolean hasMetadata(Path directory) {
        Files.exists(directory.resolve('reachability-metadata.json'))
    }

    /** The files of the application that the metadata in a directory names, besides its bean definitions. */
    private static List<String> resources(Path directory) {
        def metadata = Files.readString(directory.resolve('resource-config.json'))
        def names = metadata.findAll(/\{"pattern":"\\\\Q(.+?)\\\\E"}/) { it[1] }
        names.findAll { !it.startsWith('META-INF/micronaut/') }
    }
}
