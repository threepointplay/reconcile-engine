using System.Net;
using ReconcileEngine;

var directory = Path.Combine(Path.GetTempPath(), "Reconcile test é " + Guid.NewGuid());
Directory.CreateDirectory(directory);
try
{
    using var http = new HttpClient(new Readiness());
    var docker = new DockerFixture();
    var workspace = new Workspace(directory, docker, http);
    var progress = new List<string>();

    await Reject(() => workspace.StartAsync(progress.Add, NeverLaunchDocker, default), "compose.yaml is missing");
    Check(docker.Commands.Count == 0, "Missing configuration must fail before invoking Docker.");
    await File.WriteAllTextAsync(Path.Combine(directory, "compose.yaml"), "services: {}");
    docker.IsInstalled = false;
    await Reject(() => workspace.StartAsync(progress.Add, NeverLaunchDocker, default), "Install Docker Desktop");
    docker.IsInstalled = true;
    docker.Reply = "compose version --short";
    await Reject(() => workspace.StartAsync(progress.Add, NeverLaunchDocker, default), "Compose v2");
    docker.Reply = "config --services";
    await Reject(() => workspace.StartAsync(progress.Add, NeverLaunchDocker, default), "configuration is invalid");
    docker.Reply = "info --format {{.OSType}}";
    var offerCount = 0;
    await Reject(() => workspace.StartAsync(progress.Add, () => { offerCount++; return false; }, default), "Start Docker Desktop");
    Check(offerCount == 1, "Startup must offer to launch Docker Desktop when the engine is unavailable.");
    Console.WriteLine("PASS prerequisites, configuration and Docker Desktop prompt");

    docker.Reply = "pull --policy missing";
    await Reject(() => workspace.StartAsync(progress.Add, NeverLaunchDocker, default), "Image download failed");
    docker.Reply = "up --no-build";
    docker.Error = "bind: address already in use";
    await Reject(() => workspace.StartAsync(progress.Add, NeverLaunchDocker, default), "RECONCILE_PORT");
    docker.Error = "backend is unhealthy";
    await Reject(() => workspace.StartAsync(progress.Add, NeverLaunchDocker, default), "Flyway");
    Console.WriteLine("PASS image download, port conflict and migration diagnostics");

    docker.Reply = null;
    var address = await workspace.StartAsync(progress.Add, NeverLaunchDocker, default);
    Check(address == new Uri("http://127.0.0.1:18080/"), "Use the actual published loopback port.");
    Check(progress.Last() == "Checking the local application", "Check the proxied API after Compose is healthy.");
    Check((await workspace.InspectAsync(default)).Database == "Healthy", "Report database health.");
    Check(await workspace.StartAsync(progress.Add, NeverLaunchDocker, default) == address, "Allow an idempotent restart.");
    docker.Binding = "0.0.0.0:18080";
    await Reject(() => workspace.StartAsync(progress.Add, NeverLaunchDocker, default), "loopback health check");
    docker.Binding = "127.0.0.1:18080";
    using var unavailable = new HttpClient(new Readiness(HttpStatusCode.ServiceUnavailable));
    await Reject(
        () => new Workspace(directory, docker, unavailable).StartAsync(progress.Add, NeverLaunchDocker, default),
        "loopback health check");
    docker.Rows = DockerFixture.HealthyRows.Replace("processor|running|healthy", "processor|running|unhealthy");
    Check((await workspace.InspectAsync(default)).Address is null, "Never open the browser while a service is unhealthy.");
    Console.WriteLine("PASS readiness, loopback, repeated startup and service health");

    await workspace.StopAsync(default);
    Check(docker.Commands.Last().EndsWith("stop --timeout 40 database processor backend frontend"), "Stop only workspace services.");
    Check(docker.Commands.Where(command => command.Contains("--file")).All(command =>
        command.Contains("--project-name reconcile-v3 --project-directory . --file compose.yaml ")), "Scope every lifecycle command.");
    Check(docker.Commands.All(command => !command.Contains(" down ") && !command.Contains("--volumes")), "Keep persistent volumes.");
    Check(await workspace.LogsAsync(default) == "backend | startup complete", "Keep logs available after stopping.");
    Console.WriteLine("PASS non-destructive stop, project isolation and log access");

    var envPath = Path.Combine(directory, ".env");
    const string unrelated = "RECONCILE_PORT=18080\nCUSTOM='first line\nRECONCILE_AI_MODEL=inside value\nlast line'\n";
    await File.WriteAllTextAsync(envPath, unrelated + "export RECONCILE_V4_AI_MODE: off\nRECONCILE_AI_API_KEY='old-test-key'\n");
    var original = await workspace.ReadAiSettingsAsync(default);
    var live = new AiSettings("live", AiSettings.GroqEndpoint, AiSettings.GroqModel, "fixture-key", "15");
    docker.AiMode = "live";
    docker.ProcessorState = "running";
    Check(await workspace.SaveAiSettingsAsync(live, original, progress.Add, default) == "AI settings saved and applied.",
        "Apply settings to a running processor.");
    Check(docker.Commands.Last().EndsWith("up --no-deps --no-build --pull never --wait --wait-timeout 90 processor"),
        "Recreate only the processor when settings change.");
    var env = await File.ReadAllTextAsync(envPath);
    Check(env.StartsWith(unrelated), "Preserve unrelated settings, including multiline values.");
    Check(!env.Contains("old-test-key") && env.Contains("RECONCILE_V4_AI_MODE=\"live\""),
        "Replace the old key and mode without duplicates.");

    docker.AiMode = "off";
    docker.ProcessorState = "exited";
    var off = new AiSettings("off", live.Endpoint, live.Model, live.ApiKey, live.Timeout);
    Check((await workspace.SaveAiSettingsAsync(off, live, progress.Add, default)).Contains("next time"),
        "Defer settings for a stopped processor.");
    Check(docker.Commands.Last().EndsWith("ps --all --format {{.State}} processor"),
        "Saving settings must leave stopped services stopped.");
    Console.WriteLine("PASS local AI settings, processor-only apply, and stopped workspace");

    using var provider = new ProbeProvider();
    using var probe = new HttpClient(provider);
    await AiConnection.TestAsync(probe, live, default);
    provider.Reply = """{"choices":[false]}""";
    await Reject(() => AiConnection.TestAsync(probe, live, default), "expected structured response");
    var invalid = new AiSettings("live", "http://api.groq.com", live.Model, live.ApiKey, live.Timeout);
    await Reject(() => AiConnection.TestAsync(probe, invalid, default), "HTTPS or loopback");
    Console.WriteLine("PASS authenticated synthetic connection test and sanitized failures");
}
finally
{
    Directory.Delete(directory, recursive: true);
}

static bool NeverLaunchDocker() => throw new Exception("Docker Desktop should already be ready.");

static void Check(bool condition, string message)
{
    if (!condition)
    {
        throw new Exception(message);
    }
}

static async Task Reject(Func<Task> action, string expected)
{
    try
    {
        await action();
    }
    catch (InvalidOperationException exception) when (exception.Message.Contains(expected, StringComparison.Ordinal))
    {
        return;
    }

    throw new Exception($"Expected an error containing '{expected}'.");
}

internal sealed class DockerFixture : IDockerCommand
{
    public const string HealthyRows = "database|running|healthy\nprocessor|running|healthy\nbackend|running|healthy\nfrontend|running|healthy";
    public bool IsInstalled { get; set; } = true;
    public string? Reply { get; set; }
    public string Error { get; set; } = "Test failure";
    public string Rows { get; set; } = HealthyRows;
    public string Binding { get; set; } = "127.0.0.1:18080";
    public string AiMode { get; set; } = "off";
    public string ProcessorState { get; set; } = "";
    public List<string> Commands { get; } = [];

    public Task<CommandResult> RunAsync(string[] arguments, TimeSpan timeout, CancellationToken cancellation)
    {
        var command = string.Join(' ', arguments);
        Commands.Add(command);
        if (Reply is not null && command.Contains(Reply, StringComparison.Ordinal))
        {
            return Task.FromResult(new CommandResult(1, "", Error));
        }

        var output = command switch
        {
            "compose version --short" => "2.40.3",
            "info --format {{.OSType}}" => "linux",
            _ when command.EndsWith("config --services") => "database\nprocessor\nbackend\nfrontend\n",
            _ when command.EndsWith("config --format json processor") =>
                AiMode == "off" && ProcessorState.Length == 0
                    ? """{"services":{"processor":{"environment":{"RECONCILE_V4_AI_MODE":"off","RECONCILE_AI_API_KEY":"old-test-key"}}}}"""
                    : $$"""{"services":{"processor":{"environment":{"RECONCILE_V4_AI_MODE":"{{AiMode}}","RECONCILE_AI_ENDPOINT":"{{AiSettings.GroqEndpoint}}","RECONCILE_AI_MODEL":"{{AiSettings.GroqModel}}","RECONCILE_AI_API_KEY":"fixture-key"} } } }""",
            _ when command.EndsWith("ps --all --format {{.State}} processor") => ProcessorState,
            _ when command.Contains("ps --all") => Rows,
            _ when command.EndsWith("port frontend 8080") => Binding,
            _ when command.Contains("logs --no-color") => "backend | startup complete",
            _ => "",
        };
        return Task.FromResult(new CommandResult(0, output, ""));
    }
}

internal sealed class ProbeProvider : HttpMessageHandler
{
    public string Reply { get; set; } = """{"choices":[{"finish_reason":"stop","message":{"content":"{\"alias\":\"test-1\"}"}}]}""";

    protected override async Task<HttpResponseMessage> SendAsync(HttpRequestMessage request, CancellationToken cancellationToken)
    {
        var content = await request.Content!.ReadAsStringAsync(cancellationToken);
        if (request.Method != HttpMethod.Post || request.RequestUri?.AbsoluteUri != AiSettings.GroqEndpoint
            || request.Headers.Authorization?.Parameter != "fixture-key"
            || !content.Contains("json_schema") || !content.Contains("test-1"))
        {
            throw new Exception("The connection test must authenticate and send only a structured synthetic probe.");
        }

        return new HttpResponseMessage(HttpStatusCode.OK) { Content = new StringContent(Reply) };
    }
}

internal sealed class Readiness(HttpStatusCode status = HttpStatusCode.OK) : HttpMessageHandler
{
    protected override Task<HttpResponseMessage> SendAsync(HttpRequestMessage request, CancellationToken cancellationToken)
    {
        if (request.RequestUri != new Uri("http://127.0.0.1:18080/api/v4/workspaces"))
        {
            throw new Exception("Expected the workspace API on the actual loopback port.");
        }

        return Task.FromResult(new HttpResponseMessage(status)
        {
            Content = new StringContent("[]", System.Text.Encoding.UTF8, "application/json"),
        });
    }
}
