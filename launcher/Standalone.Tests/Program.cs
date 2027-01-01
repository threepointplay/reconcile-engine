using System.Net;
using System.Net.Sockets;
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
        var quit = address + "api/desktop/quit";
        using var forged = new HttpRequestMessage(HttpMethod.Post, quit);
        forged.Headers.Add("X-Clerklet-Session", "invalid");
        Check(!(await browser.PostAsync(quit,null)).IsSuccessStatusCode
            && !(await browser.SendAsync(forged)).IsSuccessStatusCode, "Privileged operations require the launch capability");
        Check(await app.PauseAsync() && (await browser.PostAsync(demo, null)).StatusCode == HttpStatusCode.Conflict,
            "Paused backend rejects new writes");
        app.Resume();
        (await browser.PostAsync(demo, null)).EnsureSuccessStatusCode();
        before = await browser.GetByteArrayAsync(address + export);
        Check(before.Length > 1000, "Synthetic financial evidence");
        var api = address + workspaces + "/" + sample;
        using var current = JsonDocument.Parse(await browser.GetStringAsync(api + "/current-work"));
        var suggestion = current.RootElement.GetProperty("conditions").EnumerateArray().First(item =>
            item.GetProperty("proposals").GetArrayLength() > 1);
        var advice = api + "/exceptions/" + suggestion.GetProperty("sourceExceptionId").GetString() + "/advice";
        async Task<string?> Ask()
        {
            var response = await browser.PostAsync(advice, null);
            response.EnsureSuccessStatusCode();
            using var result = JsonDocument.Parse(await response.Content.ReadAsStringAsync());
            return result.RootElement.GetProperty("status").GetString();
        }
        Check(await Ask() == "disabled", "No default provider");
        app.SaveAdvice(new AiSettings("mock", "", "", "", "15"));
        Check(await Ask() == "abstained", "Authenticated offline processor can abstain");
        app.SaveAdvice(new AiSettings("live", "http://127.0.0.1:1/completions", "fixture", "test-only-key", "15"));
        Check(app.Advice().ApiKey == "test-only-key"
            && !File.ReadAllText(Path.Combine(files.Root, "Advice.bin")).Contains("test-only-key"),
            "Windows-protected settings round trip");
        Check(await Ask() == "unavailable", "Unavailable local provider");
        app.SaveAdvice(new AiSettings("off", "", "", "", "15"));
        Check(app.Advice().ApiKey == "" && await Ask() == "disabled"
            && Enumerable.SequenceEqual(before, await browser.GetByteArrayAsync(address + export)),
            "Disabling removes the key and advice never posts");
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
        await app.FinishSwitchAsync();
        browser.DefaultRequestHeaders.Clear();
        async Task<HttpStatusCode> Navigate(string link)
        {
            using var request = new HttpRequestMessage(HttpMethod.Get, link);
            request.Headers.Add("Sec-Fetch-Site", "same-site");
            request.Headers.Add("Sec-Fetch-Mode", "navigate");
            request.Headers.Add("Sec-Fetch-Dest", "document");
            using var result = await browser.SendAsync(request);
            return result.StatusCode;
        }
        Check(await Navigate(app.Address) == HttpStatusCode.Forbidden
            && await Navigate(app.RestoredLink) == HttpStatusCode.OK
            && await Navigate(app.RestoredLink) == HttpStatusCode.Forbidden,
            "Restore allows only the single-use document handoff");
        Check(address != app.Address && Enumerable.SequenceEqual(before, await browser.GetByteArrayAsync(app.Address + export)),
            "Restored complete JSONL byte for byte on a new origin");
        using var directory = JsonDocument.Parse(await browser.GetStringAsync(app.Address + workspaces));
        Check(directory.RootElement.GetProperty("total").GetInt32() == 1, "No merge with later work");
        address = app.Address;
        await app.StopAsync();
    }
    using (var occupied = new TcpListener(IPAddress.Loopback, new Uri(address).Port))
    using (var app = new Services(files))
    {
        occupied.Start();
        try
        {
            await app.OpenAsync(CancellationToken.None);
            throw new Exception("Accepted occupied address");
        }
        catch (Services.AddressInUseException)
        {
            await app.StopAsync();
            Check(occupied.Server.IsBound, "Port conflict preserves unrelated listener");
        }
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
