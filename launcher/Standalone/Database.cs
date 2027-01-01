using System.Diagnostics;
using System.IO.Compression;
using System.Net.Sockets;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json;
using System.Text.RegularExpressions;

namespace ReconcileEngine;

internal sealed partial class Services
{
    private const int Schema = 8;
    private record Keys(string Admin, string App);
    private record Active(string Name, int Port);
    internal record Manifest(int Schema, string Digest, DateTimeOffset? Created = null);
    private Keys keys = null!;
    private Active active = null!;
    private int dbPort;

    private async Task<string> PgAsync(string tool, string[] arguments, string? input = null,
        bool admin = false, string db = "postgres", int seconds = 90)
    {
        var result = new StringBuilder();
        using var command = Start($@"postgres\bin\{tool}.exe", arguments, new()
        {
            ["PGHOST"] = "127.0.0.1",
            ["PGPORT"] = dbPort.ToString(),
            ["PGDATABASE"] = db,
            ["PGUSER"] = admin ? "manager" : "clerklet",
            ["PGPASSWORD"] = admin ? keys.Admin : keys.App,
            ["PGCONNECT_TIMEOUT"] = "5",
            ["PGCLIENTENCODING"] = "UTF8",
            ["LC_MESSAGES"] = "C",
        }, line => result.AppendLine(line));
        if (input != null) await command.StandardInput.WriteLineAsync(input);
        if (command.StartInfo.RedirectStandardInput) command.StandardInput.Close();
        using var deadline = new CancellationTokenSource(TimeSpan.FromSeconds(seconds));
        try
        {
            await command.WaitForExitAsync(deadline.Token);
        }
        catch (OperationCanceledException)
        {
            if (!command.HasExited) command.Kill();
            throw;
        }
        if (command.ExitCode != 0)
        {
            files.Log($"{tool} exited {command.ExitCode}");
            throw new IOException(tool);
        }
        return result.ToString().Trim();
    }

    private Task<string> Sql(string query, string db = "postgres", bool admin = false) =>
        PgAsync("psql", ["-XAtq", "-v", "ON_ERROR_STOP=1", "-w"], query, admin, db);

    private async Task OpenDatabaseAsync(CancellationToken cancel)
    {
        var saved = files.Read<Active>("Current.json");
        var stored = files.Read<Keys>("Access.bin", true);
        dbPort = AvailablePort();
        if (!Directory.Exists(files.Cluster))
        {
            if (saved != null || stored != null) throw new InvalidDataException("Missing database");
            files.Log("Initializing data");
            keys = new(Secret(), Secret());
            var staging = "New-" + Guid.NewGuid().ToString("N");
            var password = Path.Combine(files.Root, "initial.key");
            try
            {
                await File.WriteAllTextAsync(password, keys.Admin, cancel);
                await PgAsync("initdb", ["-D", staging, "-U", "manager", "-A", "scram-sha-256",
                    "--pwfile=initial.key", "--encoding=UTF8", "--locale=C", "--data-checksums"]);
            }
            finally { File.Delete(password); }
            // Publish the new cluster and its protected credentials together.
            files.Write(Path.Combine(staging, "Access.bin"), keys, true);
            Directory.Move(Path.Combine(files.Root, staging), files.Cluster);
        }
        if (stored == null && File.Exists(Path.Combine(files.Cluster, "Access.bin")))
        {
            File.Move(Path.Combine(files.Cluster, "Access.bin"), Path.Combine(files.Root, "Access.bin"));
            stored = files.Read<Keys>("Access.bin", true);
        }
        keys = stored ?? throw new InvalidDataException("Missing access file");

        cancel.ThrowIfCancellationRequested();
        if (File.ReadAllText(Path.Combine(files.Cluster, "PG_VERSION")).Trim() != "17")
            throw new InvalidDataException("Incompatible data");
        var log = Path.Combine(files.Logs, "database.log");
        if (File.Exists(log)) File.Move(log, log + ".old", true);
        await PgAsync("pg_ctl", ["start", "-D", "Database", "-l", @"Logs\database.log", "-w", "-t", "75",
            "-o", $"-h 127.0.0.1 -p {dbPort} -c log_min_error_statement=panic -c log_error_verbosity=terse -c log_statement=none -c log_parameter_max_length_on_error=0"]);
        database = Process.GetProcessById(int.Parse(File.ReadLines(Path.Combine(files.Cluster, "postmaster.pid")).First()));
        if (!job.Owns(database)) throw new IOException("Unowned database");
        files.Log("Data ready");
        if (saved == null)
        {
            // Never fall back to a fresh workspace if an existing selection was lost.
            var pending = files.Read<Active>("Creating.json");
            var existing = await Sql("SELECT datname FROM pg_database WHERE datname LIKE 'books%'", admin: true);
            if (existing != "" && (pending?.Name != "books" || existing != pending.Name))
                throw new InvalidDataException("Missing selection");
            if (await Sql("SELECT 1 FROM pg_roles WHERE rolname='clerklet'", admin: true) == "")
                await Sql($"CREATE ROLE clerklet LOGIN PASSWORD '{keys.App}'", admin: true);
            saved = pending ?? new("books", AvailablePort());
            if (saved.Name != "books") throw new InvalidDataException();
            files.Write("Creating.json", saved);
            if (existing == "") await CreateAsync(saved.Name);
            files.Write("Current.json", saved);
        }
        File.Delete(Path.Combine(files.Root, "Creating.json"));
        if (!Regex.IsMatch(saved.Name, "^books(_[0-9a-f]{32})?$") || saved.Port is < 1024 or > 65535)
            throw new InvalidDataException();
        active = saved;
        try { AvailablePort(active.Port); }
        catch (SocketException) { throw new AddressInUseException(); }

        var exists = await Sql("SELECT to_regclass('public.flyway_schema_history') IS NOT NULL", active.Name);
        if (exists == "t")
        {
            var version = await VersionAsync(active.Name);
            // Setup can stop after Flyway creates its history table but before V1 commits.
            if (version == 0)
            {
                if (await Sql("SELECT EXISTS (SELECT FROM pg_tables WHERE schemaname='public' AND tablename <> 'flyway_schema_history')", active.Name) == "f")
                    return;
                throw new InvalidDataException("Missing migration history");
            }
            if (version > Schema) throw new InvalidDataException("A newer Clerklet is required");
            if (version < Schema)
                await BackupAsync(Path.Combine(files.Backups, $"Before upgrade {DateTime.Now:yyyyMMdd-HHmmss}.clerklet"), version);
        }
    }

    internal sealed class AddressInUseException : IOException;

    private Task<string> CreateAsync(string name) =>
        PgAsync("createdb", ["-w", "-O", "clerklet", "-T", "template0", name], admin: true);

    private async Task<int> VersionAsync(string name) =>
        int.Parse(await Sql("SELECT coalesce(max(version::int), 0) FROM flyway_schema_history WHERE success", name));

    public async Task BackupAsync(string destination, int version = Schema)
    {
        if (!Path.GetExtension(destination).Equals(".clerklet", StringComparison.OrdinalIgnoreCase)
            || Path.GetFullPath(destination).StartsWith(files.Cluster + Path.DirectorySeparatorChar, StringComparison.OrdinalIgnoreCase))
            throw new InvalidDataException("Choose a backup file outside the live data directory.");
        var dump = Guid.NewGuid().ToString("N") + ".dump";
        var path = Path.Combine(files.Root, dump);
        var created = DateTimeOffset.UtcNow;
        var temporary = destination + "." + Guid.NewGuid().ToString("N") + ".tmp";
        try
        {
            await PgAsync("pg_dump", ["-Fc", "-w", "-f", dump, active.Name], seconds: 600);
            await PgAsync("pg_restore", ["--list", dump]);
            await using (var stream = File.OpenRead(path))
            using (var archive = ZipFile.Open(temporary, ZipArchiveMode.Create))
            {
                var hash = Convert.ToHexString(await SHA256.HashDataAsync(stream));
                using (var header = archive.CreateEntry("Clerklet.json").Open())
                    JsonSerializer.Serialize(header, new Manifest(version, hash, created));
                stream.Position = 0;
                using var content = archive.CreateEntry("work.dump", CompressionLevel.NoCompression).Open();
                await stream.CopyToAsync(content);
            }
            File.Move(temporary, destination, true);
            files.Log("Backup complete");
        }
        finally
        {
            File.Delete(path);
            File.Delete(temporary);
        }
    }

    public static Manifest Inspect(string source)
    {
        using var archive = ZipFile.OpenRead(source);
        return Inspect(archive);
    }

    private static Manifest Inspect(ZipArchive archive)
    {
        var header = archive.GetEntry("Clerklet.json") ?? throw new InvalidDataException();
        if (header.Length > 1024 || archive.GetEntry("work.dump") == null) throw new InvalidDataException();
        using var metadata = header.Open();
        var manifest = JsonSerializer.Deserialize<Manifest>(metadata);
        if (manifest == null || manifest.Schema is < 1 or > Schema) throw new InvalidDataException();
        return manifest;
    }

    public sealed class BusyException : Exception;

    public async Task RestoreAsync(string source, Manifest? expected = null)
    {
        if (!await PauseAsync()) throw new BusyException();
        try { await ReplaceAsync(source, expected); }
        catch
        {
            Resume();
            throw;
        }
    }

    private async Task ReplaceAsync(string source, Manifest? expected)
    {
        var dump = Guid.NewGuid().ToString("N") + ".dump";
        var path = Path.Combine(files.Root, dump);
        var candidate = new Active("books_" + Guid.NewGuid().ToString("N"), AvailablePort());
        try
        {
            using var archive = ZipFile.OpenRead(source);
            var manifest = Inspect(archive);
            if (expected != null && expected != manifest) throw new InvalidDataException();
            using var content = (archive.GetEntry("work.dump") ?? throw new InvalidDataException()).Open();
            await using (var stream = File.Create(path))
            {
                await content.CopyToAsync(stream);
                stream.Position = 0;
                if (Convert.ToHexString(await SHA256.HashDataAsync(stream)) != manifest.Digest)
                    throw new InvalidDataException();
            }
            await PgAsync("pg_restore", ["--list", dump]);
            await CreateAsync(candidate.Name);
            await PgAsync("pg_restore", ["-w", "--no-owner", "--no-privileges", "--exit-on-error",
                "--single-transaction", "-d", candidate.Name, dump], seconds: 600);
            if (await VersionAsync(candidate.Name) != manifest.Schema) throw new InvalidDataException();
        }
        finally { File.Delete(path); }

        // Keep the paused server until the browser receives the new origin.
        // The candidate cannot accept writes before selection is committed.
        handoff = Guid.NewGuid().ToString("N");
        var next = await LaunchBackendAsync(candidate, processorPort, CancellationToken.None);
        try
        {
            files.Write("Previous.json", active);
            files.Write("Current.json", candidate);
        }
        catch
        {
            await CloseBackendAsync(next);
            throw;
        }
        previousBackend = backend;
        backend = next;
        active = candidate;
        Resume();
        files.Log("Restored and verified");
    }
}
