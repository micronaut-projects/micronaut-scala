package io.micronaut.scala.sbt

import spock.lang.AutoCleanup
import spock.lang.IgnoreIf
import spock.lang.Specification

import java.lang.classfile.ClassFile
import java.lang.constant.ClassDesc
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.util.jar.JarEntry
import java.util.jar.JarFile
import java.util.jar.JarOutputStream
import java.util.jar.Manifest

/**
 * What the plugin passes to {@code native-image}, and to Docker, with a script in the place of each. So these tests need
 * neither. The ones that build executables are in {@link NativeImageNativeSpec} and {@link ContainerNativeImageNativeSpec}.
 */
@IgnoreIf({ os.windows })
class NativeImageFunctionalSpec extends Specification {

    /** One of the types that Micronaut AOT looks for, and that the test application does not have. */
    private static final String OPTIONAL_TYPE = 'io.reactivex.Observable'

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
        emptyJar(library)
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

    void "native-image gets a JAR that is optimised for it, and the image for the JVM another one"() {
        given:
        script('native-image', "printf '%s\\n' \"\$@\" > '${sbt.file('native-image.txt')}'")
        sbt.enable('JavaAppPackaging, NativeImagePlugin')
        sbt.replace('build.sbt', 'lazy val root = (project in file("."))', '''\
            lazy val pages = project.settings(scalaVersion := "3.9.0")

            lazy val root = (project in file("."))
              .dependsOn(pages)'''.stripIndent())
        sbt.write('pages/src/main/resources/public/start.html', '<h1>Hello</h1>')
        sbt.settings("""\
            nativeImageCommand := Seq("${sbt.file('native-image')}")

            dockerApiVersion := Some(com.typesafe.sbt.packager.docker.DockerApiVersion(1, 40))

            micronautAotEnabled := true

            LocalRootProject / micronautAotSettings += "logback.xml.to.java.enabled" -> "true"

            LocalRootProject / Runtime / fullClasspath := Def.uncached {
              val provider = fileConverter.value.toVirtualFile(file("${sbt.file('provider.jar')}").toPath)
              (LocalRootProject / Runtime / fullClasspath).value :+ Attributed.blank[xsbti.HashedVirtualFileRef](provider)
            }
            """.stripIndent())

        emptyJar(sbt.file('provider.jar'))

        when:
        def result = sbt.run('nativeImage', 'Docker / stage', 'nativeImage')
        def arguments = Files.readAllLines(sbt.file('native-image.txt'))
        def jars = classpath(arguments).findAll { it.fileName.toString().startsWith('application_') }

        then: 'each once, however often it is used'
        result.status() == 0
        result.output().count('Optimising the application for the native runtime') == 1
        result.output().count('Optimising the application for the jit runtime') == 1

        and:
        jars.size() == 1
        classpath(arguments).any { it.fileName.toString().startsWith('pages_') }
        isOptimised(jars.first(), 'native')

        and: 'what the build adds to the classpath'
        classpath(arguments).last().fileName.toString() == 'provider.jar'

        and:
        isOptimised(imageFiles().find { it.endsWith('lib/example.application-0.1.jar') }, 'jit')

        and: 'an executable does not get the resources that the generated classes replace'
        def included = resources(Path.of(metadata(arguments).last()))
        included == ['application.properties', 'public/start.html']

        and: 'the generated classes know what is not there'
        saysMissing(jars.first(), OPTIONAL_TYPE)

        when: 'a JAR that the build adds has it'
        jarWith(sbt.file('provider.jar'), OPTIONAL_TYPE)
        result = sbt.run('nativeImage')

        then:
        result.status() == 0
        result.output().count('Optimising the application for the native runtime') == 1
        !saysMissing(jars.first(), OPTIONAL_TYPE)
    }

    void "a container gets a JAR that is optimised for native-image, whatever the image has"() {
        given:
        script('docker', """\
            [ "\$1" = run ] || exit 1
            for argument in "\$@"; do
              echo "\$argument" >> '${sbt.file('docker.txt')}'
              case "\$argument" in *:/opt/graalvm) echo native > "\${argument%%:*}/application";; esac
            done
            """.stripIndent())
        sbt.enable('JavaAppPackaging, GraalVMNativeImagePlugin')
        sbt.replace('build.sbt', 'lazy val root = (project in file("."))', '''\
            lazy val pages = project.settings(scalaVersion := "3.9.0", version := "1.0", exportJars := false)

            lazy val root = (project in file("."))
              .dependsOn(pages)'''.stripIndent())
        sbt.write('pages/src/main/resources/public/start.html', '<h1>Hello</h1>')
        sbt.settings("""\
            dockerExecCommand := Seq("${sbt.file('docker')}")

            dockerApiVersion := Some(com.typesafe.sbt.packager.docker.DockerApiVersion(1, 40))

            micronautAotEnabled := true

            LocalRootProject / micronautAotSettings += "logback.xml.to.java.enabled" -> "true"

            LocalRootProject / scriptClasspathOrdering := {
              def added(name: String) = fileConverter.value.toVirtualFile((file("${sbt.directory}") / name).toPath) -> s"lib/\$name"
              added("first.jar") +: (LocalRootProject / scriptClasspathOrdering).value :+ added("last.jar")
            }
            """.stripIndent())
        def nativeJar = 'graalvm-native-image/stage/lib/example.application-0.1.jar'

        emptyJar(sbt.file('first.jar'))
        jarWith(sbt.file('last.jar'), OPTIONAL_TYPE)

        when: 'the executable is built, and an image that does not have it'
        def result = sbt.run('GraalVMNativeImage / packageBin', 'Docker / stage')
        def jvmJar = imageFiles().find { it.endsWith('lib/example.application-0.1.jar') }
        def jvmNames = imageFiles().findAll { it.parent.endsWith('lib') }*.fileName*.toString().toSorted()

        then: 'each once'
        result.status() == 0
        result.output().count('Optimising the application for the native runtime') == 1
        result.output().count('Optimising the application for the jit runtime') == 1
        isOptimised(sbt.output(nativeJar), 'native')
        isOptimised(jvmJar, 'jit')
        !saysMissing(sbt.output(nativeJar), OPTIONAL_TYPE)

        and: 'nothing else is different, whatever the build adds to the classpath'
        libraries(sbt.output(nativeJar).parent) == jvmNames
        def arguments = Files.readAllLines(sbt.file('docker.txt'))
        def names = arguments[arguments.indexOf('-cp') + 1].split(':').collect { it.substring(it.lastIndexOf('/') + 1) }
        names.take(3) == ['resources', 'first.jar', 'example.application-0.1.jar']
        names.last() == 'last.jar'
        names.contains('pages.pages-1.0.jar')

        and:
        def options = sbt.output('graalvm-native-image/micronaut-metadata.args')
        def fromFile = Files.readAllLines(options).collect { it[1..-2].replace('\\\\', '\\') }
        resources(options.resolveSibling(metadata(fromFile).last())) == ['application.properties', 'public/start.html']

        when: 'the image has the executable'
        Files.delete(sbt.output(nativeJar))
        Files.writeString(sbt.file('settings.sbt'), Files.readString(sbt.file('settings.sbt')) + '\nmicronautDockerNative := true\n')
        result = sbt.run('Docker / stage')

        then:
        result.status() == 0
        isOptimised(sbt.output(nativeJar), 'native')
        imageFiles()*.fileName*.toString() == ['application']

        when: 'the application is packaged for the JVM in the same build'
        result = sbt.run('stage')

        then:
        result.status() == 0
        isOptimised(sbt.output('universal/stage/lib/example.application-0.1.jar'), 'jit')
    }

    void "the JAR of each builder is optimised for the classpath that it has"() {
        given:
        script('native-image', "printf '%s\\n' \"\$@\" > '${sbt.file('native-image.txt')}'")
        script('docker', """\
            [ "\$1" = run ] || exit 1
            for argument in "\$@"; do
              case "\$argument" in *:/opt/graalvm) echo native > "\${argument%%:*}/application";; esac
            done
            """.stripIndent())
        sbt.enable('JavaAppPackaging, NativeImagePlugin, GraalVMNativeImagePlugin')
        sbt.settings("""\
            nativeImageCommand := Seq("${sbt.file('native-image')}")

            dockerExecCommand := Seq("${sbt.file('docker')}")

            dockerApiVersion := Some(com.typesafe.sbt.packager.docker.DockerApiVersion(1, 40))

            micronautAotEnabled := true

            Runtime / fullClasspath := Def.uncached {
              val local = fileConverter.value.toVirtualFile(file("${sbt.file('local.jar')}").toPath)
              (Runtime / fullClasspath).value :+ Attributed.blank[xsbti.HashedVirtualFileRef](local)
            }

            scriptClasspathOrdering +=
              fileConverter.value.toVirtualFile(file("${sbt.file('container.jar')}").toPath) -> "lib/container.jar"
            """.stripIndent())
        jarWith(sbt.file('local.jar'), 'io.reactivex.Single')
        jarWith(sbt.file('container.jar'), OPTIONAL_TYPE)

        when: 'both run at the same time'
        def result = sbt.run('all nativeImage GraalVMNativeImage/packageBin')
        def arguments = Files.readAllLines(sbt.file('native-image.txt'))
        def local = classpath(arguments).find { it.fileName.toString().startsWith('application_') }
        def container = sbt.output('graalvm-native-image/stage/lib/example.application-0.1.jar')

        then:
        result.status() == 0
        saysMissing(local, OPTIONAL_TYPE)
        !saysMissing(local, 'io.reactivex.Single')

        and:
        !saysMissing(container, OPTIONAL_TYPE)
        saysMissing(container, 'io.reactivex.Single')
    }

    private static List<String> libraries(Path directory) {
        Files.list(directory).withCloseable { files -> files.map { it.fileName.toString() }.sorted().toList() }
    }

    private static void emptyJar(Path file) {
        new JarOutputStream(Files.newOutputStream(file), new Manifest()).close()
    }

    private static void jarWith(Path file, String type) {
        new JarOutputStream(Files.newOutputStream(file), new Manifest()).withCloseable { jar ->
            jar.putNextEntry(new JarEntry("${type.replace('.', '/')}.class"))
            jar.write(ClassFile.of().build(ClassDesc.of(type)) { })
        }
    }

    /** Whether the generated classes in a JAR name a type as one that the application does not have. */
    private static boolean saysMissing(Path file, String type) {
        new JarFile(file.toFile()).withCloseable { jar ->
            def loader = jar.getEntry('io/micronaut/aot/generated/KnownMissingTypesOptimizationLoader.class')
            new String(jar.getInputStream(loader).bytes, StandardCharsets.ISO_8859_1).contains(type)
        }
    }

    /** Whether a JAR has generated classes that take the place of its logback.xml, for one runtime and not the other. */
    private static boolean isOptimised(Path file, String runtime) {
        def names = new JarFile(file.toFile()).withCloseable { it.entries()*.name }
        assert names.contains('io/micronaut/aot/generated/AOTApplicationContextConfigurer.class')
        assert !names.contains('logback.xml')
        names.any { it.startsWith('META-INF/native-image/') } == (runtime == 'native')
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
