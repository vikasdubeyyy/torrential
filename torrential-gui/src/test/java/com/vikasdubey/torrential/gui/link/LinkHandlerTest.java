package com.vikasdubey.torrential.gui.link;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.Function;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Nothing here touches the registry: commands go to a recording stand-in. */
class LinkHandlerTest {
    private static final String LAUNCHER = "C:\\Apps\\My Torrential\\torrential.cmd";
    private static final LinkHandler.Runner.Result FAILED = new LinkHandler.Runner.Result(1, "ERROR: not found");

    @TempDir
    Path tmp;

    private final List<List<String>> ran = new ArrayList<>();
    private String importedText;
    /** What each command answers; by default everything succeeds with no output. */
    private Function<List<String>, LinkHandler.Runner.Result> answer = c -> new LinkHandler.Runner.Result(0, "");

    private LinkHandler handler(boolean windows, Optional<String> launcher) {
        return new LinkHandler(command -> {
            ran.add(command);
            if (command.get(1).equals("import")) {
                byte[] bytes = Files.readAllBytes(Path.of(command.get(2)));
                importedText = new String(bytes, 2, bytes.length - 2, StandardCharsets.UTF_16LE);
                assertEquals((byte) 0xFF, bytes[0]);
                assertEquals((byte) 0xFE, bytes[1]);
            }
            return answer.apply(command);
        }, windows, launcher);
    }

    private static boolean queries(List<String> command, String fragment) {
        return command.get(1).equals("query") && command.get(2).contains(fragment);
    }

    @Test
    void theRegistryFileDeclaresTorrentialAsAnAppThatCanOpenMagnetLinksAndTorrentFiles() {
        String reg = LinkHandler.registryFile(LAUNCHER);
        assertTrue(reg.startsWith("Windows Registry Editor Version 5.00"));
        assertTrue(reg.contains("[HKEY_CURRENT_USER\\Software\\Torrential\\Capabilities]"));
        assertTrue(reg.contains("\"ApplicationName\"=\"Torrential\""));
        assertTrue(reg.contains("[HKEY_CURRENT_USER\\Software\\Torrential\\Capabilities\\URLAssociations]\r\n\"magnet\"=\"Torrential.Magnet\""));
        assertTrue(reg.contains("[HKEY_CURRENT_USER\\Software\\Torrential\\Capabilities\\FileAssociations]\r\n\".torrent\"=\"Torrential.Torrent\""));
        assertTrue(reg.contains("[HKEY_CURRENT_USER\\Software\\RegisteredApplications]\r\n\"Torrential\"=\"Software\\\\Torrential\\\\Capabilities\""));
        assertTrue(reg.contains("[HKEY_CURRENT_USER\\Software\\Classes\\Torrential.Magnet\\shell\\open\\command]"));
        assertTrue(reg.contains("[HKEY_CURRENT_USER\\Software\\Classes\\Torrential.Torrent\\shell\\open\\command]"));
        assertTrue(reg.contains("[HKEY_CURRENT_USER\\Software\\Classes\\.torrent\\OpenWithProgids]"));
    }

    @Test
    void theRegistryFileNeverTakesOverTheLinkTypeItselfOrTouchesTheMachine() {
        String reg = LinkHandler.registryFile(LAUNCHER);
        assertFalse(reg.contains("[HKEY_CURRENT_USER\\Software\\Classes\\magnet]"), "the program that is the default now is left alone");
        assertFalse(reg.contains("UserChoice"), "the user's own choice is never written");
        assertFalse(reg.contains("HKEY_LOCAL_MACHINE"), "only the current user's keys are written");
    }

    @Test
    void theCommandQuotesTheLauncherAndTheLinkAndEscapesThemForTheRegFile() {
        assertEquals("\"C:\\Apps\\My Torrential\\torrential.cmd\" \"%1\"", LinkHandler.command(LAUNCHER));
        assertTrue(LinkHandler.registryFile(LAUNCHER).contains(
                "@=\"\\\"C:\\\\Apps\\\\My Torrential\\\\torrential.cmd\\\" \\\"%1\\\"\""));
    }

    @Test
    void registeringImportsTheFileAndCleansUpAfterItself() throws IOException {
        handler(true, Optional.of(LAUNCHER)).register();
        assertEquals(1, ran.size());
        assertEquals(List.of("reg", "import"), ran.get(0).subList(0, 2));
        assertEquals(LinkHandler.registryFile(LAUNCHER), importedText);
        assertFalse(Files.exists(Path.of(ran.get(0).get(2))), "the temporary .reg file is deleted");
    }

    @Test
    void aRefusalFromWindowsIsReportedWithItsText() {
        answer = c -> new LinkHandler.Runner.Result(1, "ERROR: Access is denied.\n");
        IOException e = assertThrows(IOException.class, () -> handler(true, Optional.of(LAUNCHER)).register());
        assertTrue(e.getMessage().contains("Access is denied"));
    }

    @Test
    void unregisteringDeletesOnlyTheKeysThisAppWrites() throws IOException {
        answer = c -> FAILED; // no old-style registration is present
        handler(true, Optional.of(LAUNCHER)).unregister();
        assertEquals(List.of(
                List.of("reg", "delete", "HKCU\\Software\\Torrential", "/f"),
                List.of("reg", "delete", "HKCU\\Software\\RegisteredApplications", "/v", "Torrential", "/f"),
                List.of("reg", "delete", "HKCU\\Software\\Classes\\Torrential.Magnet", "/f"),
                List.of("reg", "delete", "HKCU\\Software\\Classes\\Torrential.Torrent", "/f"),
                List.of("reg", "delete", "HKCU\\Software\\Classes\\.torrent\\OpenWithProgids", "/v", "Torrential.Torrent", "/f"),
                List.of("reg", "query", "HKCU\\Software\\Classes\\magnet\\shell\\open\\command", "/ve")),
                ran);
    }

    @Test
    void anOldStyleRegistrationIsRemovedOnlyWhenItPointsAtThisApp() throws IOException {
        answer = c -> queries(c, "Classes\\magnet")
                ? new LinkHandler.Runner.Result(0, "    (Default)    REG_SZ    \"" + LAUNCHER.toLowerCase() + "\" \"%1\"\n")
                : new LinkHandler.Runner.Result(0, "");
        handler(true, Optional.of(LAUNCHER)).unregister();
        assertTrue(ran.contains(List.of("reg", "delete", "HKCU\\Software\\Classes\\magnet", "/f")));

        ran.clear();
        answer = c -> queries(c, "Classes\\magnet")
                ? new LinkHandler.Runner.Result(0, "    (Default)    REG_SZ    \"C:\\Program Files\\qBittorrent\\qbittorrent.exe\" \"%1\"\n")
                : new LinkHandler.Runner.Result(0, "");
        handler(true, Optional.of(LAUNCHER)).unregister();
        assertFalse(ran.contains(List.of("reg", "delete", "HKCU\\Software\\Classes\\magnet", "/f")),
                "another program's registration is never deleted");
    }

    @Test
    void statusIsRegisteredWhenTheUsersChoiceIsTorrential() {
        answer = c -> queries(c, "UserChoice")
                ? new LinkHandler.Runner.Result(0, "    ProgId    REG_SZ    Torrential.Magnet\n") : FAILED;
        assertEquals(LinkHandler.Status.REGISTERED, handler(true, Optional.of(LAUNCHER)).status());
    }

    @Test
    void statusIsAvailableWhenDeclaredButAnotherProgramIsStillTheChoice() {
        answer = c -> queries(c, "UserChoice")
                ? new LinkHandler.Runner.Result(0, "    ProgId    REG_SZ    qBittorrent.magnet\n")
                : new LinkHandler.Runner.Result(0, "    magnet    REG_SZ    Torrential.Magnet\n");
        assertEquals(LinkHandler.Status.AVAILABLE, handler(true, Optional.of(LAUNCHER)).status());
    }

    @Test
    void statusIsAvailableWhenDeclaredAndTheUserHasNeverChosenAnything() {
        answer = c -> queries(c, "UserChoice") ? FAILED : new LinkHandler.Runner.Result(0, "    magnet    REG_SZ    Torrential.Magnet\n");
        assertEquals(LinkHandler.Status.AVAILABLE, handler(true, Optional.of(LAUNCHER)).status());
    }

    @Test
    void statusIsNotRegisteredWhenNothingWasDeclared() {
        answer = c -> FAILED;
        assertEquals(LinkHandler.Status.NOT_REGISTERED, handler(true, Optional.of(LAUNCHER)).status());
    }

    @Test
    void onOtherSystemsOrWithoutALauncherNothingIsAvailableAndNothingIsRun() {
        assertEquals(LinkHandler.Status.UNSUPPORTED, handler(false, Optional.of(LAUNCHER)).status());
        assertEquals(LinkHandler.Status.UNSUPPORTED, handler(true, Optional.empty()).status());
        assertThrows(IOException.class, () -> handler(false, Optional.of(LAUNCHER)).register());
        assertThrows(IOException.class, () -> handler(true, Optional.empty()).unregister());
        assertTrue(ran.isEmpty());
    }

    @Test
    void theDefaultAppsPageOpensOnTorrentialsOwnList() {
        assertEquals("ms-settings:defaultapps?registeredAppUser=Torrential", LinkHandler.DEFAULT_APPS_URI);
    }

    @Test
    void aLauncherPathWithDotDotPartsIsTidiedBeforeItIsRegistered() throws IOException {
        Path app = Files.createDirectories(tmp.resolve("Torrential").resolve("app"));
        Path exe = Files.write(tmp.resolve("Torrential").resolve("Torrential.exe"), new byte[] {1});
        Optional<Path> found = LinkHandler.locateLauncher(app.resolve("..").resolve("Torrential.exe").toString(), tmp);
        assertEquals(Optional.of(exe.toAbsolutePath().normalize()), found);
    }

    @Test
    void theLauncherIsFoundInTheScriptsFolderAboveTheWorkingFolder() throws IOException {
        Path scripts = Files.createDirectories(tmp.resolve("repo").resolve("scripts"));
        Path script = Files.write(scripts.resolve("torrential.cmd"), new byte[] {1});
        Path deep = Files.createDirectories(tmp.resolve("repo").resolve("torrential-gui"));
        assertEquals(Optional.of(script.toAbsolutePath()), LinkHandler.locateLauncher(null, deep));
        assertEquals(Optional.empty(), LinkHandler.locateLauncher(null, tmp.resolve("elsewhere")));
        assertEquals(Optional.of(script.toAbsolutePath()),
                LinkHandler.locateLauncher(script.toString(), tmp.resolve("elsewhere")));
    }
}
