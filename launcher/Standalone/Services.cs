using System.Diagnostics;
using System.Net;
using System.Net.Sockets;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json;

namespace ReconcileEngine;

internal sealed partial class Services(LocalFiles files) : IDisposable
{
    private readonly ProcessJob job = new();
    private readonly HttpClient http = new(new HttpClientHandler { UseProxy = false, AllowAutoRedirect = false })
    {
        Timeout = TimeSpan.FromSeconds(3),
    };
    private Process? backend, processor, database;
    private readonly string instance = Guid.NewGuid().ToString("N");
    private readonly string processorKey = Secret();
    private static string Secret() => Convert.ToHexString(RandomNumberGenerator.GetBytes(32));
    public string Address => $"http://127.0.0.1:{active.Port}/";
    public bool Healthy => backend is { HasExited: false } && processor is { HasExited: false }
        && database is { HasExited: false };
    public event Action<DesktopRequest>? Requested;
    public event Action<string>? Stage;
    private readonly string bridge = Secret();
    private TaskCompletionSource<bool>? gate;
    private Process? previousBackend;
    private static readonly JsonSerializerOptions Json = new(JsonSerializerDefaults.Web);

    public record DesktopRequest(string Id, string Action, JsonElement Data);
    // Scope the browser capability to this Windows profile, launch and database origin.
    private string Session(int port) => Convert.ToHexString(HMACSHA256.HashData(
        Convert.FromHexString(keys.App), Encoding.UTF8.GetBytes($"desktop/{instance}/{port}")));
    public string BrowserLink => Address + "#clerklet=" + Session(active.Port);
    private string handoff = "";
    public string RestoredLink => Address + "?handoff=" + handoff + "#clerklet=" + Session(active.Port);

    private void Receive(string line)
    {
        var prefix = "clerklet " + bridge + " ";
        if (!line.StartsWith(prefix, StringComparison.Ordinal))
        {
            if (line.Contains("ERROR") || line.Contains("Exception")) files.Log($"java: {Diagnostic(line)}");
            return;
        }
        var payload = line[prefix.Length..];
        if (payload is "busy" or "paused")
        {
            gate?.TrySetResult(payload == "paused");
            return;
        }
        try
        {
            var request = JsonSerializer.Deserialize<DesktopRequest>(Convert.FromBase64String(payload), Json);
            if (request != null) Requested?.Invoke(request);
        }
        catch (Exception e) { files.Log($"Desktop request: {e.GetType().Name}"); }
    }

    public void Reply(DesktopRequest request, object result)
    {
        var message = JsonSerializer.SerializeToUtf8Bytes(new { request.Id, result }, Json);
        (previousBackend ?? backend)!.StandardInput.WriteLine(Convert.ToBase64String(message));
    }

    public async Task<bool> PauseAsync()
    {
        gate = new(TaskCreationOptions.RunContinuationsAsynchronously);
        backend!.StandardInput.WriteLine("pause");
        try { return await gate.Task.WaitAsync(TimeSpan.FromSeconds(8)); }
        catch (TimeoutException)
        {
            Resume();
            return false;
        }
    }

    public void Resume() => backend!.StandardInput.WriteLine("resume");

    private static int AvailablePort(int preferred = 0)
    {
        using var listener = new TcpListener(IPAddress.Loopback, preferred);
        listener.Start();
        return ((IPEndPoint)listener.LocalEndpoint).Port;
    }

    private Process Start(string command, string[] arguments, Dictionary<string, string>? environment = null,
        Action<string>? output = null)
    {
        // pg_ctl starts a long-lived server. It must not inherit a pipe that
        // WaitForExitAsync will drain to EOF before returning.
        var capture = !(command.EndsWith("pg_ctl.exe") && arguments[0] == "start");
        var info = new ProcessStartInfo(Path.Combine(files.Runtime, command))
        {
            WorkingDirectory = files.Root,
            CreateNoWindow = true,
            UseShellExecute = false,
            RedirectStandardOutput = capture,
            RedirectStandardError = capture,
            RedirectStandardInput = capture,
            StandardInputEncoding = capture ? new UTF8Encoding(false) : null,
        };
        foreach (var argument in arguments) info.ArgumentList.Add(argument);
        // Never inherit a development provider, Spring profile, credentials or injected JVM options.
        info.Environment.Clear();
        foreach (var name in new[] { "SystemRoot", "WINDIR", "TEMP", "TMP", "USERPROFILE", "LOCALAPPDATA",
                     "APPDATA", "COMSPEC", "SystemDrive", "USERNAME", "USERDOMAIN", "ProgramData" })
            info.Environment[name] = Environment.GetEnvironmentVariable(name);
        info.Environment["PATH"] = Environment.SystemDirectory;
        if (environment != null)
            foreach (var (name, value) in environment) info.Environment[name] = value;

        var child = Process.Start(info) ?? throw new IOException(command);
        job.Add(child);
        if (!capture) return child;
        var nameOnly = Path.GetFileNameWithoutExtension(command);
        child.OutputDataReceived += (_, e) =>
        {
            if (e.Data is not string line) return;
            if (output != null) output(line);
            else if (line.Contains("ERROR") || line.Contains("Exception"))
                files.Log($"{nameOnly}: {Diagnostic(line)}");
        };
        child.ErrorDataReceived += (_, e) =>
        {
            if (e.Data is string line && line.Length != 0) files.Log($"{nameOnly}: {Diagnostic(line)}");
        };
        child.BeginOutputReadLine();
        child.BeginErrorReadLine();
        return child;
    }

    private static string Diagnostic(string line)
    {
        // Keep the error category without SQL statements, imported values or stack traces.
        var match = System.Text.RegularExpressions.Regex.Match(line,
            @"[a-zA-Z.]+(?:Exception|Error)\b|FATAL|PANIC|ERROR|WARNING|LOG|Permission denied|Access is denied");
        return match.Success ? match.Value : "diagnostic";
    }

    public async Task OpenAsync(CancellationToken cancel)
    {
        Stage?.Invoke("Preparing local storage");
        await OpenDatabaseAsync(cancel);
        Stage?.Invoke("Getting your workspace ready");
        var port = AvailablePort();
        processor = Start(@"python\python.exe", ["-I", "-B", "-m", "processor"], new()
        {
            ["CLERKLET_PROCESSOR_KEY"] = processorKey,
            ["CLERKLET_PROCESSOR_PORT"] = port.ToString(),
        });
        ApplyAdvice(Advice());
        backend = await LaunchBackendAsync(active, port, cancel);
        Stage?.Invoke("Opening Clerklet");
    }

    private int processorPort;

    private async Task<Process> LaunchBackendAsync(Active target, int port, CancellationToken cancel)
    {
        processorPort = port;
        var origin = $"http://127.0.0.1:{target.Port}/";
        var service = $"http://127.0.0.1:{port}";
        var ui = new Uri(Path.Combine(files.Runtime, "ui") + Path.DirectorySeparatorChar).AbsoluteUri;
        var environment = new Dictionary<string, string>
        {
                ["SPRING_CONFIG_LOCATION"] = "classpath:/",
                ["SPRING_PROFILES_ACTIVE"] = "desktop",
                ["SERVER_PORT"] = target.Port.ToString(),
                ["RECONCILE_DB_URL"] = $"jdbc:postgresql://127.0.0.1:{dbPort}/{target.Name}?sslmode=disable",
                ["RECONCILE_DB_USER"] = "clerklet",
                ["RECONCILE_DB_PASSWORD"] = keys.App,
                ["RECONCILE_PROCESSOR_URL"] = service,
                ["CLERKLET_UI"] = ui,
                ["CLERKLET_PROCESSOR_KEY"] = processorKey,
                ["CLERKLET_INSTANCE"] = instance,
                ["CLERKLET_BRIDGE"] = bridge,
                ["CLERKLET_SESSION"] = Session(target.Port),
                ["CLERKLET_STAGED"] = (target != active).ToString(),
                ["CLERKLET_HANDOFF"] = handoff,
        };
        var config = Path.Combine(files.Runtime, "sharing.txt");
        if (File.Exists(config))
        {
            try
            {
                if (File.ReadAllLines(config) is [var region, var token, var version] && region is "us" or "eu")
                {
                    environment["CLERKLET_REGION"] = region;
                    environment["CLERKLET_TOKEN"] = token;
                    environment["CLERKLET_VERSION"] = version;
                }
            }
            catch (Exception e) when (e is IOException or UnauthorizedAccessException)
            {
                files.Log("Sharing configuration unavailable");
            }
        }
        var server = Start(@"java\bin\java.exe",
            ["-XX:TieredStopAtLevel=1", "-XX:+UseSerialGC", "-Xmx512m", "-jar", Path.Combine(files.Runtime, "workspace.jar")],
            environment, Receive);
        try
        {
            using var deadline = CancellationTokenSource.CreateLinkedTokenSource(cancel);
            deadline.CancelAfter(TimeSpan.FromSeconds(110));
            files.Log("Waiting for the workspace");
            while (!server.HasExited && !processor!.HasExited && !database!.HasExited)
            {
                try
                {
                    using var check = new HttpRequestMessage(HttpMethod.Get, service + "/health");
                    check.Headers.Authorization = new("Bearer", processorKey);
                    using var health = await http.SendAsync(check, deadline.Token);
                    if (health.IsSuccessStatusCode &&
                        await ReadyAsync(origin + "api/v4/workspaces/recent?page=0", "application/json", deadline.Token) &&
                        await ReadyAsync(origin, "text/html", deadline.Token) && !server.HasExited)
                    {
                        files.Log($"Ready on port {target.Port}");
                        return server;
                    }
                }
                catch (HttpRequestException) { /* The listeners are still starting. */ }
                catch (TaskCanceledException) when (!deadline.IsCancellationRequested) { }
                await Task.Delay(350, deadline.Token);
            }
            throw new IOException("A local component stopped.");
        }
        catch
        {
            if (!server.HasExited) server.Kill();
            server.Dispose();
            throw;
        }
    }

    private async Task<bool> ReadyAsync(string url, string type, CancellationToken cancel)
    {
        using var response = await http.GetAsync(url, cancel);
        return response.IsSuccessStatusCode && response.Content.Headers.ContentType?.MediaType == type
            && response.Headers.TryGetValues("X-Clerklet-Instance", out var values) && values.Single() == instance;
    }

    public AiSettings Advice()
    {
        try
        {
            var settings = files.Read<AiSettings>("Advice.bin", true);
            if (settings != null)
            {
                if (settings.Mode == "live") settings.ValidateLive();
                return settings;
            }
        }
        catch (Exception e)
        {
            files.Log($"Advice disabled: {e.GetType().Name}");
        }
        return new("off", "", "", "", "15");
    }

    public void SaveAdvice(AiSettings settings)
    {
        if (settings.Mode == "live") settings.ValidateLive();
        else settings = new(settings.Mode, "", "", "", "15");
        files.Write("Advice.bin", settings, true);
        ApplyAdvice(settings);
    }

    private void ApplyAdvice(AiSettings settings)
    {
        processor!.StandardInput.WriteLine(JsonSerializer.Serialize(settings));
        processor.StandardInput.Flush();
    }

    private static async Task CloseBackendAsync(Process? server)
    {
        if (server == null) return;
        using (server)
        {
            if (server.HasExited) return;
            server.StandardInput.Close();
            using var timeout = new CancellationTokenSource(TimeSpan.FromSeconds(35));
            try { await server.WaitForExitAsync(timeout.Token); }
            catch (OperationCanceledException)
            {
                if (!server.HasExited) server.Kill();
                throw;
            }
        }
    }

    public async Task FinishSwitchAsync()
    {
        var old = previousBackend;
        previousBackend = null;
        await CloseBackendAsync(old);
    }

    public async Task StopAsync()
    {
        files.Log("Closing");
        try
        {
            await FinishSwitchAsync();
            await CloseBackendAsync(backend);
            backend = null;
        }
        finally
        {
            if (processor is { HasExited: false }) processor.Kill();
            if (database is { HasExited: false } && job.Owns(database))
                await PgAsync("pg_ctl", ["stop", "-D", "Database", "-m", "fast", "-w", "-t", "30"]);
        }
        files.Log("Closed");
    }

    public void Dispose()
    {
        job.Dispose();
        http.Dispose();
        backend?.Dispose();
        processor?.Dispose();
        database?.Dispose();
    }
}
