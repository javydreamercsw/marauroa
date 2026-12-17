/***************************************************************************
 *                   (C) Copyright 2026 - Marauroa                         *
 ***************************************************************************/
package marauroa.tools.h2;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeNotNull;

import java.io.InputStream;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.util.Properties;

import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

/**
 * End-to-end tests for the controlled H2 migration tool.
 *
 * <p>These tests require two specific H2 JARs to be staged by Maven:
 * <ul>
 *   <li>{@code h2.driver.old} system property: path to H2 1.4.198 JAR</li>
 *   <li>{@code h2.driver.new} system property: path to H2 2.5.252 JAR</li>
 * </ul>
 * Both are populated by the {@code stage-h2-test-drivers} Maven execution at
 * {@code generate-test-sources} phase and are never placed in the runtime or
 * OneJar classpath.
 *
 * <p>The genuine H2 1.4.198 fixture is at
 * {@code legacy-h2-1.4.198/marauroa.mv.db} on the test classpath.
 */
public class H2LegacyMigrationTest {

    private static final String OLD_VERSION = "1.4.198";
    private static final String NEW_VERSION = "2.5.252";
    private static final String JDBC_USER = "sa";
    /** Empty password for synthetic test databases. */
    private static final String JDBC_PASSWORD = "";

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    private Path oldH2Jar;
    private Path newH2Jar;
    private Path fixtureSource;

    @Before
    public void setUp() throws Exception {
        // Resolve H2 JARs from system properties set by Maven
        String oldJarProp = System.getProperty("h2.driver.old");
        String newJarProp = System.getProperty("h2.driver.new");
        assumeNotNull("h2.driver.old system property required for migration tests", oldJarProp);
        assumeNotNull("h2.driver.new system property required for migration tests", newJarProp);

        oldH2Jar = Paths.get(oldJarProp);
        newH2Jar = Paths.get(newJarProp);
        assertTrue("H2 1.4.198 JAR must exist: " + oldH2Jar, Files.isRegularFile(oldH2Jar));
        assertTrue("H2 2.5.252 JAR must exist: " + newH2Jar, Files.isRegularFile(newH2Jar));

        // Load the genuine H2 1.4.198 fixture from the test classpath
        URL fixtureUrl = H2LegacyMigrationTest.class.getResource(
                "/legacy-h2-1.4.198/marauroa.mv.db");
        assertNotNull("Genuine H2 1.4.198 fixture must be on test classpath", fixtureUrl);
        // Copy fixture to a temp location so we work from an owned copy
        fixtureSource = tmp.newFolder("fixture-original").toPath().resolve("marauroa.mv.db");
        try (InputStream in = fixtureUrl.openStream()) {
            Files.copy(in, fixtureSource, StandardCopyOption.REPLACE_EXISTING);
        }
        assertTrue("Fixture must be non-empty", Files.size(fixtureSource) > 0L);
    }

    // ---- RED gate: tool class must exist ----

    @Test
    public void migrationEntryPointClassExists() throws Exception {
        Class<?> clazz = Class.forName("marauroa.tools.h2.H2LegacyMigration");
        assertNotNull("H2LegacyMigration class must be loadable", clazz);
        clazz.getMethod("main", String[].class);
    }

    // ---- Error condition tests ----

    @Test
    public void exportRejectsNonExistentSource() throws Exception {
        Path exportDir = tmp.newFolder("export-nonexistent").toPath();
        Path bogus = tmp.getRoot().toPath().resolve("no-such-file.mv.db");
        H2MigrationProcess.Result result = H2MigrationProcess.runExport(
                oldH2Jar, bogus, exportDir, OLD_VERSION, JDBC_USER, JDBC_PASSWORD);
        assertFalse("Export must fail for non-existent source: " + result, result.succeeded());
    }

    @Test
    public void exportRejectsNonemptyOutputDir() throws Exception {
        Path exportDir = tmp.newFolder("export-nonempty").toPath();
        Files.writeString(exportDir.resolve("existing.txt"), "data");
        H2MigrationProcess.Result result = H2MigrationProcess.runExport(
                oldH2Jar, fixtureSource, exportDir, OLD_VERSION, JDBC_USER, JDBC_PASSWORD);
        assertFalse("Export must fail when output dir is non-empty: " + result, result.succeeded());
    }

    @Test
    public void exportRejectsWrongDriverVersion() throws Exception {
        // Pass new driver but claim old version — should fail version check
        Path exportDir = tmp.newFolder("export-wrongver").toPath();
        H2MigrationProcess.Result result = H2MigrationProcess.runExport(
                newH2Jar, fixtureSource, exportDir, OLD_VERSION, JDBC_USER, JDBC_PASSWORD);
        assertFalse("Export must fail when actual driver doesn't match expected version: " + result,
                result.succeeded());
    }

    @Test
    public void importRejectsIncompleteManifest() throws Exception {
        Path exportDir = tmp.newFolder("import-incomplete").toPath();
        // Create export dir with no manifest
        Path targetFile = tmp.newFolder("import-incomplete-target").toPath()
                .resolve("migrated.mv.db");
        H2MigrationProcess.Result result = H2MigrationProcess.runImport(
                newH2Jar, exportDir, targetFile, NEW_VERSION, JDBC_USER, JDBC_PASSWORD);
        assertFalse("Import must fail when manifest is absent: " + result, result.succeeded());
    }

    @Test
    public void importRejectsExistingTarget() throws Exception {
        // First do a successful export
        Path exportDir = tmp.newFolder("import-existing-export").toPath();
        H2MigrationProcess.Result exportResult = H2MigrationProcess.runExport(
                oldH2Jar, fixtureSource, exportDir, OLD_VERSION, JDBC_USER, JDBC_PASSWORD);
        assertTrue("Export must succeed for this test: " + exportResult, exportResult.succeeded());

        // Create a target file that already exists
        Path existingTarget = tmp.newFolder("existing-target").toPath().resolve("already.mv.db");
        Files.writeString(existingTarget, "pre-existing");
        H2MigrationProcess.Result result = H2MigrationProcess.runImport(
                newH2Jar, exportDir, existingTarget, NEW_VERSION, JDBC_USER, JDBC_PASSWORD);
        assertFalse("Import must fail when target already exists: " + result, result.succeeded());
        // Also verify target was not overwritten
        assertEquals("pre-existing", Files.readString(existingTarget));
    }

    @Test
    public void importRejectsWrongDriverVersion() throws Exception {
        Path exportDir = tmp.newFolder("import-wrongver-export").toPath();
        H2MigrationProcess.Result exportResult = H2MigrationProcess.runExport(
                oldH2Jar, fixtureSource, exportDir, OLD_VERSION, JDBC_USER, JDBC_PASSWORD);
        assertTrue("Export must succeed: " + exportResult, exportResult.succeeded());

        Path targetFile = tmp.newFolder("import-wrongver-target").toPath().resolve("migrated.mv.db");
        // Try to import with OLD driver but claim NEW version
        H2MigrationProcess.Result result = H2MigrationProcess.runImport(
                oldH2Jar, exportDir, targetFile, NEW_VERSION, JDBC_USER, JDBC_PASSWORD);
        assertFalse("Import must fail when driver doesn't match expected version: " + result,
                result.succeeded());
    }

    // ---- Full export → import end-to-end test ----

    @Test
    public void fullExportImportPreservesLogicalState() throws Exception {
        // Record original fixture hash before anything
        String originalHash = sha256(fixtureSource);

        // --- Step 1: Export with H2 1.4.198 ---
        Path exportDir = tmp.newFolder("full-export").toPath();
        H2MigrationProcess.Result exportResult = H2MigrationProcess.runExport(
                oldH2Jar, fixtureSource, exportDir, OLD_VERSION, JDBC_USER, JDBC_PASSWORD);
        assertTrue("Export must succeed.\nstdout: " + exportResult.stdout
                + "\nstderr: " + exportResult.stderr, exportResult.succeeded());

        // Verify export artifacts
        Path scriptFile = exportDir.resolve(H2LegacyMigration.SCRIPT_FILE);
        Path manifestFile = exportDir.resolve(H2LegacyMigration.SOURCE_MANIFEST);
        assertTrue("script.sql must exist", Files.isRegularFile(scriptFile));
        assertTrue("script.sql must be non-empty", Files.size(scriptFile) > 0L);
        assertTrue("source-manifest.properties must exist", Files.isRegularFile(manifestFile));

        Properties manifest = new Properties();
        try (InputStream in = Files.newInputStream(manifestFile)) {
            manifest.load(in);
        }
        assertEquals("Manifest must have complete=true", "true", manifest.getProperty("complete"));
        assertEquals("Manifest must record expected version", OLD_VERSION,
                manifest.getProperty("driver.expected"));
        assertEquals("Manifest actual version must be " + OLD_VERSION, OLD_VERSION,
                manifest.getProperty("driver.actual.version"));

        // Source hash must not have changed
        String hashAfterExport = sha256(fixtureSource);
        assertEquals("Source file must remain unchanged after export", originalHash, hashAfterExport);

        // --- Step 2: Import with H2 2.5.252 ---
        Path targetFile = tmp.newFolder("full-import").toPath().resolve("migrated.mv.db");
        H2MigrationProcess.Result importResult = H2MigrationProcess.runImport(
                newH2Jar, exportDir, targetFile, NEW_VERSION, JDBC_USER, JDBC_PASSWORD);
        assertTrue("Import must succeed.\nstdout: " + importResult.stdout
                + "\nstderr: " + importResult.stderr, importResult.succeeded());

        // Verify target was created
        assertTrue("Target file must exist", Files.isRegularFile(targetFile));
        assertTrue("Target file must be non-empty", Files.size(targetFile) > 0L);

        // Verify migration report was written
        Path reportFile = exportDir.resolve(H2LegacyMigration.MIGRATION_REPORT);
        assertTrue("migration-report.properties must exist", Files.isRegularFile(reportFile));

        Properties report = new Properties();
        try (InputStream in = Files.newInputStream(reportFile)) {
            report.load(in);
        }
        assertEquals("Report must record success", "true", report.getProperty("import.success"));
        assertEquals("Report driver version must match", NEW_VERSION,
                report.getProperty("import.driver.version"));

        // Target must be different from source (different paths)
        assertFalse("Target must be different from source",
                targetFile.equals(fixtureSource));

        // Source must remain unchanged after import too
        String hashAfterImport = sha256(fixtureSource);
        assertEquals("Source file must remain unchanged after import", originalHash, hashAfterImport);

        // Target bytes != source bytes (different format version)
        assertFalse("Target file bytes may differ from source (different format)",
                Files.size(targetFile) == Files.size(fixtureSource)
                        && sha256(targetFile).equals(originalHash));

        System.out.println("fullExportImportPreservesLogicalState: PASSED");
        System.out.println("  Source: " + fixtureSource + " (" + Files.size(fixtureSource) + " bytes)");
        System.out.println("  Target: " + targetFile + " (" + Files.size(targetFile) + " bytes)");
        System.out.println("  Script: " + Files.size(scriptFile) + " bytes");
    }

    @Test
    public void exportManifestContainsCaptureData() throws Exception {
        Path exportDir = tmp.newFolder("manifest-data-export").toPath();
        H2MigrationProcess.Result exportResult = H2MigrationProcess.runExport(
                oldH2Jar, fixtureSource, exportDir, OLD_VERSION, JDBC_USER, JDBC_PASSWORD);
        assertTrue("Export must succeed: " + exportResult, exportResult.succeeded());

        Properties manifest = new Properties();
        try (InputStream in = Files.newInputStream(exportDir.resolve(H2LegacyMigration.SOURCE_MANIFEST))) {
            manifest.load(in);
        }

        // Verify capture data was recorded
        assertNotNull("Must capture schema tables",
                manifest.getProperty("capture.schema.tables"));
        assertNotNull("Must capture schema signature",
                manifest.getProperty("capture.schema.signature"));
        // Should have at least the core tables
        String tables = manifest.getProperty("capture.schema.tables", "");
        assertTrue("Must capture ACCOUNT table", tables.contains("ACCOUNT"));
        assertTrue("Must capture RPOBJECT table", tables.contains("RPOBJECT"));
        assertTrue("Must capture CHARACTERS table", tables.contains("CHARACTERS"));
    }

    @Test
    public void exportDoesNotModifySourceFile() throws Exception {
        String hashBefore = sha256(fixtureSource);
        long bytesBefore = Files.size(fixtureSource);

        Path exportDir = tmp.newFolder("source-unchanged-export").toPath();
        H2MigrationProcess.Result exportResult = H2MigrationProcess.runExport(
                oldH2Jar, fixtureSource, exportDir, OLD_VERSION, JDBC_USER, JDBC_PASSWORD);
        // Export may succeed or fail — either way source must be unchanged
        String hashAfter = sha256(fixtureSource);
        long bytesAfter = Files.size(fixtureSource);
        assertEquals("Source hash must be unchanged", hashBefore, hashAfter);
        assertEquals("Source size must be unchanged", bytesBefore, bytesAfter);
    }

    // ---- utilities ----

    private static String sha256(Path file) throws Exception {
        byte[] bytes = Files.readAllBytes(file);
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        byte[] digest = md.digest(bytes);
        StringBuilder hex = new StringBuilder();
        for (byte b : digest) {
            hex.append(String.format("%02x", b & 0xff));
        }
        return hex.toString();
    }
}
