using System.Security.AccessControl;
using System.Security.Cryptography;
using System.Security.Principal;
using System.Text.Json;

namespace ReconcileEngine;

internal sealed class LocalFiles
{
    public string Root { get; }
    public string Logs => Path.Combine(Root, "Logs");
    public string Cluster => Path.Combine(Root, "Database");
    public string Backups => Path.Combine(Root, "Backups");
    public string Runtime { get; } = Path.Combine(AppContext.BaseDirectory, "runtime");
    private readonly object logLock = new();

    public LocalFiles(string root)
    {
        Root = root;
        using var identity = WindowsIdentity.GetCurrent();
        var user = identity.User!;
        var access = new DirectorySecurity();
        access.SetAccessRuleProtection(true, false);
        access.AddAccessRule(new FileSystemAccessRule(user, FileSystemRights.FullControl,
            InheritanceFlags.ContainerInherit | InheritanceFlags.ObjectInherit,
            PropagationFlags.None, AccessControlType.Allow));
        var directory = new DirectoryInfo(root);
        if (!directory.Exists) directory.Create(access);
        directory.Refresh();
        if ((directory.Attributes & FileAttributes.ReparsePoint) != 0)
            throw new IOException("Unexpected data directory.");
        directory.SetAccessControl(access);
        Directory.CreateDirectory(Logs);
        Directory.CreateDirectory(Backups);
    }

    public void Log(string message)
    {
        lock (logLock)
        {
            try
            {
                var file = new FileInfo(Path.Combine(Logs, "Clerklet.log"));
                if (file.Exists && file.Length > 512_000) File.Move(file.FullName, file.FullName + ".old", true);
                File.AppendAllText(file.FullName, $"{DateTimeOffset.Now:O} {message}{Environment.NewLine}");
            }
            catch (Exception e) when (e is IOException or UnauthorizedAccessException)
            {
                System.Diagnostics.Trace.WriteLine(e.GetType().Name);
            }
        }
    }

    public T? Read<T>(string name, bool secret = false) where T : class
    {
        var path = Path.Combine(Root, name);
        if (!File.Exists(path)) return null;
        var bytes = File.ReadAllBytes(path);
        if (secret) bytes = ProtectedData.Unprotect(bytes, null, DataProtectionScope.CurrentUser);
        return JsonSerializer.Deserialize<T>(bytes) ?? throw new InvalidDataException();
    }

    public void Write<T>(string name, T value, bool secret = false)
    {
        var bytes = JsonSerializer.SerializeToUtf8Bytes(value);
        if (secret) bytes = ProtectedData.Protect(bytes, null, DataProtectionScope.CurrentUser);
        var file = Path.Combine(Root, name);
        var temporary = file + ".tmp";
        using (var stream = File.Create(temporary))
        {
            stream.Write(bytes);
            stream.Flush(true);
        }
        File.Move(temporary, file, true);
    }
}
