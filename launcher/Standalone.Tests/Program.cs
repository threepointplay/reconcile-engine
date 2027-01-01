using System.Net;
using System.Net.Http.Json;
using System.Text.Json;
using ReconcileEngine;

// Run beside the staged runtime with a unique, disposable user directory.
try
{
    var files = new LocalFiles(Path.Combine(Path.GetFullPath(args[0]), Guid.NewGuid().ToString("N")));
    using var browser = new HttpClient(new HttpClientHandler { UseProxy = false });
    const string workspaces = "api/v4/workspaces";
    const string sample = "1683c444-f29a-4610-9387-f245b82fee04";
    const string export = workspaces + "/" + sample + "/export";
    byte[] before;
    string address;
    using (var app = new Services(files))
    {
        await app.OpenAsync(CancellationToken.None);
        address = app.Address;
        Check(app.Healthy && app.Advice().Mode == "off", "First launch, advice off");
        Check((await browser.GetStringAsync(address + "workspaces/" + sample + "/audit")).Contains("<app-workspace"), "Deep link");
        var demo = address + workspaces + "/demo";
        using var foreign = new HttpRequestMessage(HttpMethod.Post, demo);
        foreign.Headers.Add("Origin", "https://example.com");
        using var host = new HttpRequestMessage(HttpMethod.Get, address);
        host.Headers.Host = "example.com";
        Check((await browser.SendAsync(foreign)).StatusCode == HttpStatusCode.Forbidden
            && (await browser.SendAsync(host)).StatusCode == HttpStatusCode.Forbidden
            && (await browser.PostAsync(demo, null)).StatusCode == HttpStatusCode.Forbidden, "Browser boundary");
        browser.DefaultRequestHeaders.Add("Origin", address.TrimEnd('/'));
        (await browser.PostAsync(demo, null)).EnsureSuccessStatusCode();
        before = await browser.GetByteArrayAsync(address + export);
        Check(before.Length > 1000, "Synthetic financial evidence");
        var backup = Path.Combine(files.Backups, "test.clerklet");
        await app.BackupAsync(backup);
        var corrupt = Path.Combine(files.Backups, "corrupt.clerklet");
        await File.WriteAllBytesAsync(corrupt, [1, 2, 3]);
        try
        {
            await app.RestoreAsync(corrupt);
            throw new Exception("Accepted corrupt backup");
        }
        catch (InvalidDataException) { }
        Check(app.Address == address && app.Healthy, "Corrupt restore rejected");
        var extra = Guid.NewGuid();
        (await browser.PostAsJsonAsync(address + workspaces, new { requestId = extra, name = "After backup" }))
            .EnsureSuccessStatusCode();
        await app.RestoreAsync(backup);
        browser.DefaultRequestHeaders.Clear();
        Check(address != app.Address && Enumerable.SequenceEqual(before, await browser.GetByteArrayAsync(app.Address + export)),
            "Restored complete JSONL byte for byte on a new origin");
        using var directory = JsonDocument.Parse(await browser.GetStringAsync(app.Address + workspaces));
        Check(directory.RootElement.GetProperty("total").GetInt32() == 1, "No merge with later work");
        address = app.Address;
        await app.StopAsync();
    }
    using (var app = new Services(files))
    {
        await app.OpenAsync(CancellationToken.None);
        Check(address == app.Address && Enumerable.SequenceEqual(before, await browser.GetByteArrayAsync(address + export)),
            "Stable origin and financial history after restart");
        await app.StopAsync();
    }
    return 0;
}
catch (Exception e)
{
    Console.Error.WriteLine(e);
    return 1;
}

static void Check(bool condition, string name)
{
    if (!condition) throw new InvalidOperationException(name);
    Console.WriteLine($"PASS {name}");
}
