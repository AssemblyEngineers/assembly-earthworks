package earthworks.studio;

import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.api.SiteFiles;
import org.assemblyengine.studio.api.Viewport;
import org.assemblyengine.studio.extensions.ExtensionCalls.Notice;
import org.assemblyengine.studio.extensions.ExtensionSession;
import org.assemblyengine.studio.extensions.ModuleContext;
import org.assemblyengine.studio.lsp.UnavailableLanguageServer;

/// Opens the installed offline fixture through the same lock, consent and module loader as Studio.
final class FixtureDiscovery implements ExtensionSession.Host {
  private final Path fixture;
  private final ReviewWorkspace workspace;
  private final CompletableFuture<Viewport.Overlay> savedTerrain = new CompletableFuture<>();
  private String actionId;

  private FixtureDiscovery(Path fixture, ReviewWorkspace workspace) {
    this.fixture = fixture;
    this.workspace = workspace;
  }

  /// The fixtureSite task must have installed the assembled component in build/fixture.
  static void verify(ReviewWorkspace workspace) throws Exception {
    var host = new FixtureDiscovery(Path.of("build/fixture"), workspace);
    var session =
        new ExtensionSession(
            host.fixture,
            Path.of("studio/build/discovery"),
            host,
            (component, _) -> component.equals("earthworks"),
            host::fail,
            host::fail);
    try {
      SwingUtilities.invokeAndWait(session::start);
      session.ready().get(10, TimeUnit.SECONDS);
      var loaded = onEdt(session::loadedModules);
      if (loaded.size() != 1 || !"extension.earthworks.action.solve".equals(host.actionId)) {
        if (host.savedTerrain.isCompletedExceptionally()) host.savedTerrain.get();
        throw new AssertionError("The installed Earthworks module did not register Solve.");
      }
      var overlay = host.savedTerrain.get(10, TimeUnit.SECONDS);
      if (overlay.primitives().stream()
          .noneMatch(primitive ->
              primitive instanceof Viewport.ShadedColumn column
                  && column.colorToken().equals("earth-fill"))) {
        throw new AssertionError("The installed Earthworks module did not shade the saved fill.");
      }
    } finally {
      SwingUtilities.invokeAndWait(() -> {
        session.close();
        workspace.close();
      });
    }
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
            () -> {});
    return new ModuleContext(
        fixture, workspace.selection(), workspace.camera(), services, this::fail);
  }

  @Override
  public void started(ExtensionSession.LoadedModule module) {
    var context = module.context();
    actionId =
        context.actions().stream()
            .filter(action -> action.id().equals("solve"))
            .map(action -> ModuleContext.actionId(module.name(), action.id()))
            .findFirst()
            .orElse(null);
    context.onContributionsChanged(() -> {
      var overlay = context.overlays().get("cut-fill");
      if (overlay != null) savedTerrain.complete(overlay.get());
    });
  }

  @Override
  public void stopped(ExtensionSession.LoadedModule module) {
    // The real session owns the contribution context and closes it after unmounting.
  }

  @Override
  public void loadNotices(List<Notice> notices) {
    notices.forEach(this::fail);
  }

  private void fail(Notice notice) {
    savedTerrain.completeExceptionally(
        new AssertionError(notice.message() + "\n" + notice.details()));
  }

  private static <T> T onEdt(Callable<T> action) throws Exception {
    var task = new FutureTask<>(action);
    SwingUtilities.invokeAndWait(task);
    return task.get();
  }
}
