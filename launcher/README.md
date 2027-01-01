# Windows launcher

The [standalone Windows candidate](../docs/standalone/README.md) builds from Standalone. The rest of this guide covers ReconcileEngine, the Docker launcher. They share branding and settings validation and use different data stores.

Clerklet.exe is a WinForms utility for the existing Compose workspace.
The installed Docker Desktop Linux engine runs the application. The launcher
uses the release directory beside the executable, the `reconcile-v3`
Compose project and the existing `workspace-db` volume.

Use the x64 .NET SDK pinned in [global.json](global.json) on Windows. From
this directory, run the launcher checks and publish the self-contained
executable.

```powershell
dotnet run --project ReconcileEngine.Tests -c Release
dotnet publish ReconcileEngine -c Release -warnaserror
```

The executable is written to
`ReconcileEngine/bin/Release/net10.0-windows/win-x64/publish/Clerklet.exe`.
Place it beside a release `compose.yaml` before launching. Build and test
commands require the SDK. The published executable includes the runtime.

The launcher uses a fixed local Docker Desktop Linux pipe. Both entry points
use Compose health checks, resolve the published frontend port and probe the
local API. Stop only stops the four workspace services. Closing the launcher
leaves running services available in the browser.

To check packaging against the historical Docker image versions, run these commands from the repository root. These images predate the Clerklet UI. Use a source Compose build to exercise the redesign. Before release, align all version fields with newly verified images.

```powershell
./scripts/package-windows.ps1 -ImageVersion v4.1.0
./scripts/test-windows-package.ps1 -ZipPath dist/windows/clerklet-v4.1.1-windows-x64.zip
```
