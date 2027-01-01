package earthworks.studio;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.api.SiteFiles;
import org.assemblyengine.studio.api.Viewport;
import org.assemblyengine.studio.api.Workspace;
import org.assemblyengine.studio.artifacts.WorldFormat;
import org.assemblyengine.studio.artifacts.WorldInspection;
import org.assemblyengine.studio.extensions.ExtensionCalls.Notice;
import org.assemblyengine.studio.extensions.ExtensionSession;
import org.assemblyengine.studio.extensions.ExtensionSession.LoadedModule;
import org.assemblyengine.studio.extensions.LoadPrompt;
import org.assemblyengine.studio.extensions.ModuleContext;
import org.assemblyengine.studio.json.Json;
import org.assemblyengine.studio.lsp.UnavailableLanguageServer;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Runs Studio's extension lifecycle against the assembled component installed by fixtureSite.
final class FixtureDiscoveryTest implements ExtensionSession.Host {
  private static final String COMPONENT = "earthworks";
  private static final String COMPONENTS = ".ae-world/components";
  private static final String LOCK = "world.lock";
  private static final Path FIXTURE = Path.of(System.getProperty("earthworks.fixture"));
  private final ReviewWorkspace workspace =
      new ReviewWorkspace(new StudioContributionsTest.TestTokens());
  private final CompletableFuture<Viewport.Overlay> savedTerrain = new CompletableFuture<>();
  private final List<Notice> notices = new CopyOnWriteArrayList<>();
  @TempDir Path temporary;
  private Path site;
  private WorldInspection.World world;
  private ExtensionSession session;
  private LoadedModule mounted;
  private LoadedModule unmounted;

  @Test
  void lockedModuleRegistersSolveAndSavedTerrainUntilSiteCloses() throws Exception {
    String pin = (String) componentPins(readLock(FIXTURE)).get(COMPONENT);

    openSite(FIXTURE);

    SwingUtilities.invokeAndWait(() -> {
      assertTrue(notices.isEmpty(), notices::toString);
      assertEquals(
          List.of(COMPONENT), session.loadedModules().stream().map(LoadedModule::name).toList());
      assertEquals(pin, mounted.fingerprint());
    });
    var overlay = savedTerrain.get(10, TimeUnit.SECONDS);
    assertTrue(
        overlay.primitives().stream()
            .anyMatch(primitive ->
                primitive instanceof Viewport.ShadedColumn column
                    && column.colorToken().equals("earth-fill")),
        "The saved grade should shade its fill");

    SwingUtilities.invokeAndWait(() -> {
      assertSolveAvailable();
      session.close();
      assertContributionsRemoved();
      assertTrue(notices.isEmpty(), notices::toString);
    });
  }

  @Test
  void missingStudioEntryLeavesTheComponentUnmounted() throws Exception {
    var invalid = siteWithEntry(Optional.empty());

    openSite(invalid);

    assertStudioEntryRejected("Invalid members in studio");
  }

  @Test
  void studioEntryAbsentFromNestedJarLeavesTheComponentUnmounted() throws Exception {
    var invalid = siteWithEntry(Optional.of("earthworks.studio.MisspelledEntry"));

    openSite(invalid);

    assertStudioEntryRejected("Studio entry class is absent from its nested jar");
  }

  /// What Studio learns of the world from `ae world inspect` before it opens a session in it.
  private static WorldInspection.World inspected(Path root) throws IOException {
    return new WorldInspection.World(
        WorldFormat.read(root, "earthworks_gate", "bay"),
        new WorldInspection.Assembly(
            "bay",
            "minecraft:overworld",
            new WorldInspection.Point(0, -64, 0),
            new WorldInspection.Point(15, 8, 15)),
        null);
  }

  /// Consent and cache belong to this case so discovery starts from the installed bytes each time.
  private void openSite(Path root) throws Exception {
    world = inspected(root);
    site = world.format().root();
    session =
        new ExtensionSession(
            site,
            world,
            temporary.resolve("studio"),
            LoadPrompt.onReturn((component, _) -> component.equals(COMPONENT)),
            this::report,
            this::report);
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      // Studio names an element with its assembly, and a design file from the top of the world.
      workspace.select("bay.grade", "bay/grade.ae", Map.of("solved", Workspace.SolveState.CURRENT));
      session.start(this);
    });
    session.ready().get(10, TimeUnit.SECONDS);
  }

  /// Solve must be offered for the selected grade after Studio has read its saved files.
  private void assertSolveAvailable() {
    var solve =
        mounted.context().actions().stream()
            .filter(action -> action.id().equals("solve"))
            .findFirst()
            .orElseThrow();
    assertEquals(
        "extension.earthworks.action.solve", ModuleContext.actionId(mounted.name(), solve.id()));
    assertEquals(Optional.empty(), solve.unavailableReason().get());
  }

  /// Inspect the closed context and its host registrations before the test workspace clears them.
  private void assertContributionsRemoved() {
    assertEquals(mounted, unmounted);
    assertTrue(session.loadedModules().isEmpty());
    assertTrue(mounted.context().actions().isEmpty(), "Actions survived site close");
    assertTrue(mounted.context().overlays().isEmpty(), "Overlays survived site close");
    assertTrue(workspace.tools.isEmpty(), "Tools survived site close");
    assertTrue(workspace.stores.isEmpty(), "Checkpoint stores survived site close");
  }

  /// An entry refusal must identify this component and leave no partially registered module.
  private void assertStudioEntryRejected(String diagnostic) throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      assertTrue(session.loadedModules().isEmpty());
      assertNull(mounted);
      assertTrue(workspace.tools.isEmpty());
      assertTrue(workspace.stores.isEmpty());
      assertEquals(1, notices.size(), notices::toString);
      var notice = notices.getFirst();
      assertTrue(notice.message().contains(COMPONENT), notice::message);
      assertTrue(notice.details().contains(diagnostic), notice::details);
    });
  }

  /// Re-pin the altered descriptor so Studio reaches the entry check after verifying the archive.
  private Path siteWithEntry(Optional<String> entry) throws IOException, NoSuchAlgorithmException {
    var root = Files.createDirectory(temporary.resolve("site"));
    var installed = Files.createDirectories(root.resolve(COMPONENTS));
    TestWorld.declare(FIXTURE, root);
    try (var jars = Files.list(FIXTURE.resolve(COMPONENTS))) {
      for (var jar : jars.toList()) Files.copy(jar, installed.resolve(jar.getFileName()));
    }

    var lock = readLock(FIXTURE);
    var pins = componentPins(lock);
    String original = (String) pins.get(COMPONENT);
    String filename = original.substring("sha256:".length()) + ".jar";
    var changed = changeEntry(installed.resolve(filename), entry);
    byte[] digest = MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(changed));
    String fingerprint = HexFormat.of().formatHex(digest);
    Files.move(changed, installed.resolve(fingerprint + ".jar"));
    pins.put(COMPONENT, "sha256:" + fingerprint);
    Files.writeString(root.resolve(LOCK), Json.encode(lock));
    return root;
  }

  /// Only the descriptor changes. The nested Studio jar still contains the release classes.
  private Path changeEntry(Path original, Optional<String> entry) throws IOException {
    var changed = Files.copy(original, temporary.resolve("earthworks.jar"));
    try (var archive = FileSystems.newFileSystem(changed)) {
      var descriptor = archive.getPath("/component.json");
      var component = Json.object(Json.read(descriptor));
      var studio = Json.object(component.get("studio"));
      if (entry.isPresent()) studio.put("entry", entry.orElseThrow());
      else studio.remove("entry");
      Files.writeString(descriptor, Json.encode(component));
    }
    return changed;
  }

  private static Map<String, Object> readLock(Path root) {
    return Json.object(Json.read(root.resolve(LOCK)));
  }

  private static Map<String, Object> componentPins(Map<String, Object> lock) {
    return Json.object(lock.get("components"));
  }

  @Override
  public ModuleContext createContext(String component) {
    var services =
        new ModuleContext.Services(
            component,
            new UnavailableLanguageServer(),
            _ -> Optional.empty(),
            workspace.jobs(),
            workspace.proposedEdits(),
            workspace::tool,
            workspace::checkpointStore,
            (_, _) -> new SiteFiles.NotApplied(),
            _ -> false,
            _ -> () -> {},
            new ModuleContext.ShapeServices(_ -> Optional.empty(), _ -> {}, _ -> Optional.empty()),
            new NoHostActions(),
            _ -> {},
            () -> {});
    return new ModuleContext(
        world, workspace.selection(), workspace.camera(), services, this::report);
  }

  @Override
  public void started(LoadedModule module) {
    mounted = module;
    module.context().onContributionsChanged(() -> captureSavedTerrain(module.context()));
    captureSavedTerrain(module.context());
  }

  /// Read the registered snapshot on the EDT after the background file read publishes it.
  private void captureSavedTerrain(ModuleContext context) {
    var overlay = context.overlays().get("cut-fill");
    if (overlay != null) savedTerrain.complete(overlay.get());
  }

  @Override
  public void stopped(LoadedModule module) {
    unmounted = module;
  }

  @Override
  public void loadNotices(List<Notice> reported) {
    reported.forEach(this::report);
  }

  private void report(Notice notice) {
    notices.add(notice);
    savedTerrain.completeExceptionally(
        new AssertionError(notice.message() + "\n" + notice.details()));
  }

  @AfterEach
  void closeWorkspace() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      try {
        if (session != null) session.close();
      } finally {
        workspace.close();
      }
    });
  }

  /// The module asks for none of Studio's own commands.
  private static final class NoHostActions implements ModuleContext.HostActions {
    @Override
    public Optional<String> unavailableReason(String actionId) {
      return Optional.of("Not offered by this test");
    }

    @Override
    public void run(String actionId) {
      throw new AssertionError("The module asked Studio to run " + actionId);
    }

    @Override
    public Optional<String> unavailableReason(String actionId, String kit) {
      return unavailableReason(actionId);
    }

    @Override
    public void run(String actionId, String kit) {
      run(actionId);
    }
  }
}
