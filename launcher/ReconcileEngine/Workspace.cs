using System.Globalization;

namespace ReconcileEngine;

internal sealed record WorkspaceStatus(string Docker, string Database, string Application, Uri? Address);

internal sealed class Workspace(string releaseDirectory, IDockerCommand docker, HttpClient http)
{
    private static readonly TimeSpan ProbeTimeout = TimeSpan.FromSeconds(8);
    private static readonly string[] Services = ["database", "processor", "backend", "frontend"];
    private static readonly string[] Compose =
        ["compose", "--ansi", "never", "--project-name", "reconcile-v3", "--project-directory", ".", "--file", "compose.yaml"];
    private const string DockerHelp = "Start Docker Desktop in Linux containers mode and wait for its engine to be ready.";

    public async Task<WorkspaceStatus> InspectAsync(CancellationToken cancellation)
    {
        if (!docker.IsInstalled)
        {
            return new("Docker Desktop required", "Unknown", "Unavailable", null);
        }

        if (!await HasComposeAsync(cancellation))
        {
            return new("Compose v2 required", "Unknown", "Unavailable", null);
        }

        if (!await EngineReadyAsync(cancellation))
        {
            return new("Engine unavailable", "Unknown", "Unavailable", null);
        }

        return await InspectServicesAsync(cancellation);
    }

    public async Task<Uri> StartAsync(
        Action<string> progress, Func<bool> offerDocker, CancellationToken cancellation)
    {
        progress("Checking prerequisites");
        RequireConfiguration();
        await RequireComposeAsync(cancellation);
        await ValidateConfigurationAsync(cancellation);
        if (!await EngineReadyAsync(cancellation))
        {
            if (!offerDocker())
            {
                throw new InvalidOperationException(DockerHelp);
            }

            progress("Waiting for Docker Desktop");
            using var deadline = CancellationTokenSource.CreateLinkedTokenSource(cancellation);
            deadline.CancelAfter(TimeSpan.FromMinutes(2));
            try
            {
                do
                {
                    await Task.Delay(TimeSpan.FromSeconds(2), deadline.Token);
                }
                while (!await EngineReadyAsync(deadline.Token));
            }
            catch (OperationCanceledException) when (!cancellation.IsCancellationRequested)
            {
                throw new InvalidOperationException($"The Docker engine did not become ready. {DockerHelp}");
            }
        }

        progress("Checking and downloading release images");
        var pull = await RunComposeAsync(["pull", "--policy", "missing", .. Services], TimeSpan.FromMinutes(20), cancellation);
        if (!pull.Succeeded)
        {
            throw new InvalidOperationException(
                "Image download failed. Check your internet connection and access to the versioned release images, then retry.");
        }

        progress("Starting services and waiting for readiness");
        var start = await RunComposeAsync(
            ["up", "--no-build", "--pull", "never", "--wait", "--wait-timeout", "180", .. Services],
            TimeSpan.FromMinutes(4), cancellation);
        if (!start.Succeeded)
        {
            throw new InvalidOperationException(StartupError(start));
        }

        progress("Checking the local application");
        var status = await InspectServicesAsync(cancellation);
        return status.Address
            ?? throw new InvalidOperationException("The workspace did not pass its loopback health check. Open View Logs and retry after the services are healthy.");
    }

    public async Task StopAsync(CancellationToken cancellation)
    {
        await RequireReadyEngineAsync(cancellation);
        await ValidateConfigurationAsync(cancellation);
        var result = await RunComposeAsync(["stop", "--timeout", "40", .. Services], TimeSpan.FromMinutes(3), cancellation);
        if (!result.Succeeded)
        {
            throw new InvalidOperationException("Compose could not stop the workspace. Check Docker Desktop and try again.");
        }
    }

    public async Task<AiSettings> ReadAiSettingsAsync(CancellationToken cancellation)
    {
        RequireConfiguration();
        await RequireComposeAsync(cancellation);
        var result = await RunComposeAsync(["config", "--format", "json", "processor"], ProbeTimeout, cancellation);
        if (!result.Succeeded)
        {
            throw new InvalidOperationException("Compose could not read the AI settings. Check the local .env file.");
        }

        return AiSettings.FromCompose(result.Output);
    }

    public async Task<string> SaveAiSettingsAsync(
        AiSettings settings, AiSettings original, Action<string> progress, CancellationToken cancellation)
    {
        try
        {
            settings.Save(releaseDirectory, original);
        }
        catch (Exception exception) when (exception is IOException or UnauthorizedAccessException)
        {
            throw new InvalidOperationException("Could not save AI settings. Check write access to the release folder and its .env file.");
        }

        var effective = await ReadAiSettingsAsync(cancellation);
        if (effective.Mode != settings.Mode || effective.Endpoint != settings.Endpoint
            || effective.Model != settings.Model || effective.ApiKey != settings.ApiKey)
        {
            throw new InvalidOperationException(
                "Settings saved to .env, but Compose resolved different values. Check for environment overrides before starting the application.");
        }

        const string nextStart = "AI settings saved. They will apply the next time you start the application.";
        if (!await EngineReadyAsync(cancellation))
        {
            return nextStart;
        }

        var status = await RunComposeAsync(["ps", "--all", "--format", "{{.State}}", "processor"], ProbeTimeout, cancellation);
        if (!status.Succeeded)
        {
            throw new InvalidOperationException("AI settings saved. Start the application to apply them.");
        }

        if (!status.Output.Split('\n', StringSplitOptions.TrimEntries).Any(state => state is "running" or "restarting"))
        {
            return nextStart;
        }

        progress("Applying AI settings to the processor");
        // Compose recreates the processor when its environment changes. A plain restart retains the old environment.
        var result = await RunComposeAsync(
            ["up", "--no-deps", "--no-build", "--pull", "never", "--wait", "--wait-timeout", "90", "processor"],
            TimeSpan.FromMinutes(2), cancellation);
        if (!result.Succeeded)
        {
            throw new InvalidOperationException("AI settings saved. The processor did not become healthy. Use Start Application to retry.");
        }

        return "AI settings saved and applied.";
    }

    public async Task<string> LogsAsync(CancellationToken cancellation)
    {
        await RequireReadyEngineAsync(cancellation);
        RequireConfiguration();
        var result = await RunComposeAsync(["logs", "--no-color", "--tail", "120", .. Services], ProbeTimeout, cancellation);
        if (!result.Succeeded)
        {
            throw new InvalidOperationException("Compose could not read the logs. Check Docker Desktop and the release configuration.");
        }

        return string.IsNullOrWhiteSpace(result.Output) ? "No workspace logs are available." : result.Output;
    }

    private async Task<WorkspaceStatus> InspectServicesAsync(CancellationToken cancellation)
    {
        if (!File.Exists(Path.Combine(releaseDirectory, "compose.yaml")))
        {
            return new("Ready", "Unknown", "Missing compose.yaml", null);
        }

        var result = await RunComposeAsync(
            ["ps", "--all", "--format", "{{.Service}}|{{.State}}|{{.Health}}", .. Services],
            ProbeTimeout, cancellation);
        if (!result.Succeeded)
        {
            return new("Ready", "Unknown", "Check release configuration", null);
        }

        var rows = result.Output.Split('\n', StringSplitOptions.RemoveEmptyEntries | StringSplitOptions.TrimEntries)
            .Select(line => line.Split('|')).Where(row => row.Length == 3).ToArray();
        var database = rows.FirstOrDefault(row => row[0] == "database");
        var databaseStatus = database switch
        {
            [_, "running", "healthy"] => "Healthy",
            [_, "running", "unhealthy"] => "Unhealthy",
            [_, "running", _] => "Starting",
            [_, "restarting", _] => "Starting",
            null => "Not started",
            _ => "Stopped",
        };
        var ready = Services.All(service =>
            rows.Count(row => row[0] == service) == 1
            && rows.Any(row => row is [var name, "running", "healthy"] && name == service));
        if (!ready)
        {
            var application = rows.Length == 0 ? "Not started"
                : rows.All(row => row[1] == "exited") ? "Stopped"
                : rows.Any(row => row[2] == "unhealthy") ? "Unhealthy"
                : "Not ready";
            return new("Ready", databaseStatus, application, null);
        }

        var binding = await RunComposeAsync(["port", "frontend", "8080"], ProbeTimeout, cancellation);
        var address = binding.Succeeded ? LoopbackAddress(binding.Output.Trim()) : null;
        if (address is null || !await ApiReadyAsync(address, cancellation))
        {
            return new("Ready", databaseStatus, "Loopback API unavailable", null);
        }

        return new("Ready", databaseStatus, "Running", address);
    }

    internal static Uri? LoopbackAddress(string binding)
    {
        const string prefix = "127.0.0.1:";
        return binding.StartsWith(prefix, StringComparison.Ordinal)
            && int.TryParse(binding.AsSpan(prefix.Length), NumberStyles.None, CultureInfo.InvariantCulture, out var port)
            && port is > 0 and <= 65535
            ? new UriBuilder("http", "127.0.0.1", port).Uri
            : null;
    }

    private async Task<bool> ApiReadyAsync(Uri address, CancellationToken cancellation)
    {
        try
        {
            using var response = await http.GetAsync(
                new Uri(address, "/api/v4/workspaces"), HttpCompletionOption.ResponseHeadersRead, cancellation);
            return response.IsSuccessStatusCode && response.Content.Headers.ContentType?.MediaType == "application/json";
        }
        catch (Exception exception) when (exception is HttpRequestException
            || (exception is OperationCanceledException && !cancellation.IsCancellationRequested))
        {
            return false;
        }
    }

    private void RequireConfiguration()
    {
        if (!File.Exists(Path.Combine(releaseDirectory, "compose.yaml")))
        {
            throw new InvalidOperationException("compose.yaml is missing. Extract the complete release ZIP into one folder.");
        }
    }

    private async Task ValidateConfigurationAsync(CancellationToken cancellation)
    {
        RequireConfiguration();
        var result = await RunComposeAsync(["config", "--services"], ProbeTimeout, cancellation);
        var configured = result.Output.Split('\n', StringSplitOptions.TrimEntries | StringSplitOptions.RemoveEmptyEntries);
        if (!result.Succeeded || configured.Length != Services.Length || !Services.All(configured.Contains))
        {
            throw new InvalidOperationException("Compose configuration is invalid. Re-extract the release and check any local .env settings.");
        }
    }

    private async Task RequireComposeAsync(CancellationToken cancellation)
    {
        if (!docker.IsInstalled)
        {
            throw new InvalidOperationException("Install Docker Desktop and start it in Linux containers mode.");
        }

        if (!await HasComposeAsync(cancellation))
        {
            throw new InvalidOperationException("Docker Compose v2 is unavailable. Update or repair Docker Desktop.");
        }
    }

    private async Task RequireReadyEngineAsync(CancellationToken cancellation)
    {
        await RequireComposeAsync(cancellation);
        if (!await EngineReadyAsync(cancellation))
        {
            throw new InvalidOperationException(DockerHelp);
        }
    }

    private async Task<bool> HasComposeAsync(CancellationToken cancellation) =>
        (await docker.RunAsync(["compose", "version", "--short"], ProbeTimeout, cancellation)).Succeeded;

    private async Task<bool> EngineReadyAsync(CancellationToken cancellation)
    {
        var result = await docker.RunAsync(["info", "--format", "{{.OSType}}"], ProbeTimeout, cancellation);
        return result.Succeeded && result.Output.Trim() == "linux";
    }

    private Task<CommandResult> RunComposeAsync(string[] arguments, TimeSpan timeout, CancellationToken cancellation) =>
        docker.RunAsync([.. Compose, .. arguments], timeout, cancellation);

    private static string StartupError(CommandResult result)
    {
        var detail = result.Error + result.Output;
        if (detail.Contains("already allocated", StringComparison.OrdinalIgnoreCase)
            || detail.Contains("address already in use", StringComparison.OrdinalIgnoreCase)
            || detail.Contains("ports are not available", StringComparison.OrdinalIgnoreCase))
        {
            return "The workspace port is in use. Set RECONCILE_PORT to a free port in the release folder's .env file and retry.";
        }

        return "The services did not become healthy. Open View Logs and check the database and backend for initialization or Flyway migration errors.";
    }
}
