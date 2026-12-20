package com.Fusion.Btremix.tools.btxc.fixture

import com.Fusion.Btremix.definition.fixture.FixtureCaseResult
import com.Fusion.Btremix.definition.fixture.FixtureJson5Parser
import com.Fusion.Btremix.definition.fixture.FixtureReport
import com.Fusion.Btremix.definition.fixture.FixtureRunner
import com.Fusion.Btremix.definition.fixture.FixtureSuite
import com.Fusion.Btremix.definition.packages.DevicePackageReader
import com.Fusion.Btremix.definition.packages.DevicePackageValidator
import com.Fusion.Btremix.definition.packages.DriverPackage
import com.Fusion.Btremix.definition.packages.DriverPackageReader
import com.Fusion.Btremix.definition.packages.DriverPackageValidator
import com.Fusion.Btremix.definition.session.ResolvedDriverBundle
import com.Fusion.Btremix.driver.DriverVmFactory
import com.Fusion.Btremix.driver.QuickJsVm
import com.Fusion.Btremix.protocol.extension.ProtocolExtensionRegistry
import com.Fusion.Btremix.tools.btxc.BtxcCompiler
import com.Fusion.Btremix.tools.btxc.BtxcException
import com.Fusion.Btremix.tools.btxc.BundlePackCompiler
import com.Fusion.Btremix.tools.btxc.CompiledBundle
import com.Fusion.Btremix.tools.btxc.DriverPackCompiler
import com.Fusion.Btremix.tools.btxc.StdLibraryResolver
import java.io.PrintStream
import java.nio.file.Files
import java.nio.file.Path
import kotlin.streams.toList

data class FixtureRunSummary(
    val totalCases: Int,
    val passedCases: Int,
    val reports: List<Pair<String, FixtureReport>>,
) {
    val allPassed: Boolean get() = totalCases > 0 && passedCases == totalCases
}

object BtxcFixtureCommand {
    fun run(
        inputPath: Path,
        library: StdLibraryResolver,
        filterGlob: String? = null,
        out: PrintStream = System.out,
        err: PrintStream = System.err,
        extensionRegistry: ProtocolExtensionRegistry = ProtocolExtensionRegistry(),
        driverVmFactory: DriverVmFactory = DriverVmFactory { QuickJsVm() },
        driverLibs: List<Path> = emptyList(),
    ): FixtureRunSummary {
        val normalized = inputPath.toAbsolutePath().normalize()
        if (!Files.exists(normalized)) {
            throw BtxcException("Input path does not exist: $normalized")
        }

        val packFixtures = discoverPackFixtures(normalized, library)
        if (packFixtures.isEmpty()) {
            throw BtxcException("No *.btfixture.json5 files found under $normalized")
        }

        val effectiveDriverLibs = if (driverLibs.isNotEmpty()) driverLibs else discoverDefaultDriverLibs(normalized)
        val driverRegistry = loadDriverLibrary(effectiveDriverLibs)

        val compiler = BtxcCompiler(extensionRegistry = extensionRegistry, library = library)
        val validator = DevicePackageValidator(extensionRegistry)
        val reader = DevicePackageReader()

        val filterRegex = filterGlob?.let(::globToRegex)
        val reports = mutableListOf<Pair<String, FixtureReport>>()
        var totalCases = 0
        var passedCases = 0

        val bundles = mutableMapOf<Path, CompiledBundle>()
        for ((packFile, fixtureFiles) in packFixtures) {
            val owner = BundlePackCompiler.owner(packFile)
            val pkg = if (owner == null) {
                validator.validate(reader.read(compiler.compile(packFile).dcpkgBytes)).devices.single()
            } else {
                val bundle = bundles.getOrPut(owner) { BundlePackCompiler(compiler).compile(owner) }
                val id = bundle.sources[packFile] ?: continue
                bundle.devicePackage.devices.single { it.definitionId == id }
            }
            val driverBundle by lazy {
                pkg.definition.driverRef?.let { ref ->
                    val baseDriver = driverRegistry[ref.id]
                        ?: throw BtxcException(
                            "Device pack '${pkg.packageId}' requires driver '${ref.id}', which was not found in --driver-lib",
                        )
                    ResolvedDriverBundle(base = baseDriver.driver, overlay = pkg.driver)
                } ?: pkg.driver?.let { ResolvedDriverBundle(base = it) }
            }
            val vmFactory = if (pkg.definition.manifest.requiresDriver) driverVmFactory else null

            for (fixtureFile in fixtureFiles) {
                val parsed = FixtureJson5Parser.parse(Files.readString(fixtureFile), fixtureFile.toString())
                val filteredCases = if (filterRegex == null) {
                    parsed.cases
                } else {
                    parsed.cases.filter { testCase ->
                        val candidates = listOf(
                            testCase.name,
                            parsed.name,
                            fixtureFile.fileName.toString(),
                            "${pkg.definition.id}/${fixtureFile.fileName}/${testCase.name}",
                        )
                        candidates.any { filterRegex.matches(it) }
                    }
                }
                if (filteredCases.isEmpty()) continue

                val filteredSuite = FixtureSuite(
                    name = parsed.name,
                    transport = parsed.transport,
                    deviceName = parsed.deviceName,
                    cases = filteredCases,
                )
                val report = FixtureRunner.run(
                    definition = pkg.definition,
                    driverBytes = pkg.driver?.bytes,
                    suite = filteredSuite,
                    extensionRegistry = extensionRegistry,
                    driverVmFactory = vmFactory,
                    driverBundle = driverBundle,
                )
                reports += "${pkg.definition.id} (${fixtureFile.fileName})" to report
                totalCases += report.totalCount
                passedCases += report.passedCount
                printReport(pkg.definition.id, fixtureFile, report, out, err)
            }
        }

        if (totalCases == 0) {
            val suffix = filterGlob?.let { " matching filter '$it'" }.orEmpty()
            throw BtxcException("No fixture cases found$suffix under $normalized")
        }

        out.println("btxc test summary: $passedCases/$totalCases cases passed across ${reports.size} suite(s)")
        return FixtureRunSummary(totalCases = totalCases, passedCases = passedCases, reports = reports)
    }

    private fun discoverPackFixtures(
        input: Path,
        library: StdLibraryResolver,
    ): List<Pair<Path, List<Path>>> {
        if (Files.isRegularFile(input) && input.fileName.toString() != BundlePackCompiler.MANIFEST) {
            if (!input.fileName.toString().endsWith(".btfixture.json5")) {
                throw BtxcException("Expected a *.btfixture.json5 file or directory, got $input")
            }
            val packFile = findPackSourceForFixture(input)
                ?: throw BtxcException("Cannot locate parent *.btdsl.json5 for fixture $input")
            return listOf(packFile to listOf(input))
        }

        val root = if (input.fileName.toString() == BundlePackCompiler.MANIFEST) input.parent else input
        val packSources = Files.walk(root).use { stream ->
            stream.filter {
                Files.isRegularFile(it) &&
                    it.fileName.toString().endsWith(".btdsl.json5") &&
                    it.fileName.toString() != DriverPackCompiler.DRIVER_MANIFEST_FILENAME &&
                    it.fileName.toString() != BundlePackCompiler.MANIFEST &&
                    !it.fileName.toString().endsWith(".draft.btdsl.json5")
            }
                .filter { file -> file.none { it.toString() == "_templates" } && !library.contains(file) }
                .sorted()
                .toList()
        }

        return packSources.mapNotNull { source ->
            val fixturesDir = source.parent?.resolve("fixtures") ?: return@mapNotNull null
            if (!Files.isDirectory(fixturesDir)) return@mapNotNull null
            val fixtures = Files.walk(fixturesDir).use { stream ->
                stream.filter { Files.isRegularFile(it) && it.fileName.toString().endsWith(".btfixture.json5") }
                    .sorted()
                    .toList()
            }
            if (fixtures.isEmpty()) null else source to fixtures
        }
    }

    private fun findPackSourceForFixture(fixtureFile: Path): Path? {
        var dir = fixtureFile.parent
        repeat(4) {
            if (dir == null) return null
            val candidates = Files.list(dir).use { stream ->
                stream.filter {
                    Files.isRegularFile(it) &&
                        it.fileName.toString().endsWith(".btdsl.json5") &&
                        it.fileName.toString() != DriverPackCompiler.DRIVER_MANIFEST_FILENAME
                }
                    .sorted()
                    .toList()
            }
            if (candidates.isNotEmpty()) {
                return candidates.firstOrNull { it.fileName.toString() == "device.btdsl.json5" } ?: candidates.first()
            }
            dir = dir.parent
        }
        return null
    }

    private fun discoverDefaultDriverLibs(input: Path): List<Path> {
        val candidates = linkedSetOf<Path>()
        var cursor: Path? = if (Files.isDirectory(input)) input else input.parent
        repeat(4) {
            val dir = cursor
            if (dir != null) {
                val driversDir = dir.resolve("drivers")
                if (Files.isDirectory(driversDir)) candidates.add(driversDir)
                cursor = dir.parent
            }
        }
        return candidates.toList()
    }

    private fun loadDriverLibrary(driverLibs: List<Path>): Map<String, DriverPackage> {
        if (driverLibs.isEmpty()) return emptyMap()
        val driverCompiler = DriverPackCompiler()
        val driverReader = DriverPackageReader()
        val driverValidator = DriverPackageValidator()
        val map = linkedMapOf<String, DriverPackage>()
        driverLibs.forEach { libPath ->
            val abs = libPath.toAbsolutePath().normalize()
            if (!Files.exists(abs)) {
                throw BtxcException("Driver library path does not exist: $abs")
            }
            if (Files.isRegularFile(abs)) {
                val pkg = loadSingleDriver(abs, driverCompiler, driverReader, driverValidator)
                map[pkg.driverId] = pkg
            } else {
                val files = Files.walk(abs).use { stream ->
                    stream.filter {
                        Files.isRegularFile(it) &&
                            (it.fileName.toString().endsWith(".drpkg", ignoreCase = true) ||
                                it.fileName.toString() == DriverPackCompiler.DRIVER_MANIFEST_FILENAME)
                    }.sorted().toList()
                }
                files.forEach { file ->
                    val pkg = loadSingleDriver(file, driverCompiler, driverReader, driverValidator)
                    map[pkg.driverId] = pkg
                }
            }
        }
        return map
    }

    private fun loadSingleDriver(
        file: Path,
        compiler: DriverPackCompiler,
        reader: DriverPackageReader,
        validator: DriverPackageValidator,
    ): DriverPackage {
        val bytes = if (file.fileName.toString() == DriverPackCompiler.DRIVER_MANIFEST_FILENAME) {
            compiler.compile(file).drpkgBytes
        } else {
            Files.readAllBytes(file)
        }
        return validator.validate(reader.read(bytes, file.fileName.toString()))
    }

    private fun printReport(
        packageId: String,
        fixtureFile: Path,
        report: FixtureReport,
        out: PrintStream,
        err: PrintStream,
    ) {
        out.println("[$packageId] ${report.suiteName} (${fixtureFile.fileName}): ${report.passedCount}/${report.totalCount} passed")
        report.cases.forEach { result: FixtureCaseResult ->
            if (result.passed) {
                out.println("  PASS  ${result.name} (${result.stepsExecuted} steps)")
            } else {
                val failure = result.failure!!
                err.println("  FAIL  ${result.name} at step #${failure.stepIndex} (${failure.opName}): ${failure.message}")
                if (!failure.detail.isNullOrBlank()) {
                    failure.detail!!.lines().forEach { line -> err.println("        $line") }
                }
            }
        }
    }

    private fun globToRegex(glob: String): Regex {
        val sb = StringBuilder("^")
        for (ch in glob) {
            when (ch) {
                '*' -> sb.append(".*")
                '?' -> sb.append('.')
                '.', '(', ')', '[', ']', '{', '}', '+', '^', '$', '|', '\\' -> sb.append('\\').append(ch)
                else -> sb.append(ch)
            }
        }
        sb.append('$')
        return Regex(sb.toString(), RegexOption.IGNORE_CASE)
    }
}
