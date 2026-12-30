# Windows launcher

ReconcileEngine.exe is a WinForms utility for the existing Compose workspace.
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
`ReconcileEngine/bin/Release/net10.0-windows/win-x64/publish/ReconcileEngine.exe`.
Place it beside a release `compose.yaml` before launching. Build and test
commands require the SDK. The published executable includes the runtime.

The launcher uses a fixed local Docker Desktop Linux pipe. Both entry points
use Compose health checks, resolve the published frontend port and probe the
local API. Stop only stops the four workspace services. Closing the launcher
leaves running services available in the browser.

To build the v4.1.1 Windows ZIP with the existing v4.1.0 backend and frontend
images and the updated processor, run these commands from the repository root.

```powershell
./scripts/package-windows.ps1 -ImageVersion v4.1.0
./scripts/test-windows-package.ps1 -ZipPath dist/windows/reconcile-engine-v4.1.1-windows-x64.zip
```
