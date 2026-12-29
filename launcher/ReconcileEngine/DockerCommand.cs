using System.Diagnostics;
using System.Text;

namespace ReconcileEngine;

internal sealed record CommandResult(int ExitCode, string Output, string Error)
{
    public bool Succeeded => ExitCode == 0;
}

internal interface IDockerCommand
{
    bool IsInstalled { get; }

    Task<CommandResult> RunAsync(string[] arguments, TimeSpan timeout, CancellationToken cancellation);
}

internal sealed class DockerCommand(string releaseDirectory) : IDockerCommand
{
    private const string LinuxEngine = "npipe:////./pipe/dockerDesktopLinuxEngine";

    private static readonly string[] DesktopDirectories =
    [
        Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.ProgramFiles), "Docker", "Docker"),
        Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "Programs", "DockerDesktop"),
    ];

    public bool IsInstalled => FindCli() is not null;

    public static string? FindDesktop() =>
        DesktopDirectories.Select(directory => Path.Combine(directory, "Docker Desktop.exe"))
            .FirstOrDefault(File.Exists);

    public async Task<CommandResult> RunAsync(
        string[] arguments, TimeSpan timeout, CancellationToken cancellation)
    {
        var executable = FindCli()
            ?? throw new InvalidOperationException("Install Docker Desktop and start it in Linux containers mode.");
        var start = new ProcessStartInfo(executable)
        {
            WorkingDirectory = releaseDirectory,
            UseShellExecute = false,
            CreateNoWindow = true,
            RedirectStandardOutput = true,
            RedirectStandardError = true,
            StandardOutputEncoding = Encoding.UTF8,
            StandardErrorEncoding = Encoding.UTF8,
        };
        start.Environment.Remove("DOCKER_CONTEXT");
        start.Environment.Remove("DOCKER_HOST");
        start.ArgumentList.Add("--host");
        start.ArgumentList.Add(LinuxEngine);
        foreach (var argument in arguments)
        {
            start.ArgumentList.Add(argument);
        }

        using var process = Process.Start(start)
            ?? throw new InvalidOperationException("Windows could not start the Docker CLI.");
        using var deadline = CancellationTokenSource.CreateLinkedTokenSource(cancellation);
        deadline.CancelAfter(timeout);
        var output = process.StandardOutput.ReadToEndAsync(deadline.Token);
        var error = process.StandardError.ReadToEndAsync(deadline.Token);

        try
        {
            await Task.WhenAll(process.WaitForExitAsync(deadline.Token), output, error);
        }
        catch (OperationCanceledException)
        {
            try
            {
                if (!process.HasExited)
                {
                    process.Kill(entireProcessTree: true);
                }
            }
            catch (InvalidOperationException)
            {
                // The CLI exited while the timeout was being handled.
            }

            cancellation.ThrowIfCancellationRequested();
            return new CommandResult(-1, "", "Docker command timed out.");
        }

        return new CommandResult(process.ExitCode, await output, await error);
    }

    private static string? FindCli()
    {
        var desktopCli = DesktopDirectories
            .Select(directory => Path.Combine(directory, "resources", "bin", "docker.exe"))
            .FirstOrDefault(File.Exists);
        if (desktopCli is not null)
        {
            return desktopCli;
        }

        return (Environment.GetEnvironmentVariable("PATH") ?? "")
            .Split(Path.PathSeparator, StringSplitOptions.RemoveEmptyEntries | StringSplitOptions.TrimEntries)
            .Select(directory => directory.Trim('"'))
            .Where(Path.IsPathFullyQualified)
            .Select(directory => Path.Combine(directory, "docker.exe"))
            .FirstOrDefault(File.Exists);
    }
}
