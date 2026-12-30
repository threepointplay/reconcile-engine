using System.Globalization;
using System.Text.Json;
using System.Text.RegularExpressions;

namespace ReconcileEngine;

internal sealed class AiSettings(string mode, string endpoint, string model, string apiKey, string timeout)
{
    public const string GroqEndpoint = "https://api.groq.com/openai/v1/chat/completions";
    public const string GroqModel = "openai/gpt-oss-120b";

    private const string ModeKey = "RECONCILE_V4_AI_MODE";
    private const string EndpointKey = "RECONCILE_AI_ENDPOINT";
    private const string ModelKey = "RECONCILE_AI_MODEL";
    private const string ApiKeyKey = "RECONCILE_AI_API_KEY";

    // Match whole Compose assignments, including multiline quoted values.
    private static readonly Regex Assignment = new(
        """(?m)^[ \t]*(?:export[ \t]+)?(?<key>[\w.-]+)[ \t]*(?:[=:][ \t]*(?:'(?:\\'|[^'])*'|"(?:\\["\\]|[^"])*"|[^\r\n]*))?[ \t]*(?:#[^\r\n]*)?(?:\r?\n|$)""",
        RegexOptions.NonBacktracking);

    public string Mode { get; } = mode;
    public string Endpoint { get; } = endpoint;
    public string Model { get; } = model;
    public string ApiKey { get; } = apiKey;
    public string Timeout { get; } = timeout;

    public static AiSettings FromCompose(string output)
    {
        try
        {
            using var config = JsonDocument.Parse(output);
            var environment = config.RootElement.GetProperty("services").GetProperty("processor").GetProperty("environment");
            string Read(string key, string fallback = "") =>
                environment.TryGetProperty(key, out var value) ? value.GetString() ?? fallback : fallback;

            var mode = Read(ModeKey).Trim().ToLowerInvariant();
            return new(mode is "mock" or "live" ? mode : "off", Read(EndpointKey), Read(ModelKey),
                Read(ApiKeyKey), Read("RECONCILE_AI_TIMEOUT", "15"));
        }
        catch (Exception exception) when (exception is JsonException or InvalidOperationException or KeyNotFoundException)
        {
            throw new InvalidOperationException("Compose could not read the processor's AI settings.");
        }
    }

    public Uri ValidateLive()
    {
        if (!Uri.TryCreate(Endpoint, UriKind.Absolute, out var address)
            || address.Host.Length == 0 || Endpoint.Any(character => char.IsWhiteSpace(character) || char.IsControl(character))
            || Endpoint.IndexOfAny(['?', '#', '\\']) >= 0 || address.UserInfo.Length > 0
            || !(address.Scheme == "https" || (address.Scheme == "http" && IsLoopback(address))))
        {
            throw new InvalidOperationException("Enter an HTTPS or loopback HTTP Chat Completions endpoint.");
        }

        if (Model.Length == 0 || Model.Any(char.IsControl))
        {
            throw new InvalidOperationException("Enter a model name.");
        }

        if ((!IsLoopback(address) && ApiKey.Length == 0) || ApiKey.Any(character => character is <= ' ' or >= '\u007f'))
        {
            throw new InvalidOperationException("Enter an API key as a single printable token. Remote endpoints require a key.");
        }

        _ = ConnectionTimeout();
        return address;
    }

    public TimeSpan ConnectionTimeout()
    {
        if (!double.TryParse(Timeout, NumberStyles.Float, CultureInfo.InvariantCulture, out var seconds)
            || !double.IsFinite(seconds) || seconds is <= 0 or > 120)
        {
            throw new InvalidOperationException("Set RECONCILE_AI_TIMEOUT in .env to a value between 0 and 120 seconds.");
        }

        return TimeSpan.FromSeconds(Math.Min(seconds, 17));
    }

    public void Save(string directory, AiSettings original)
    {
        var changes = new Dictionary<string, string>();
        void AddChange(string name, string value, string previous)
        {
            if (value != previous)
            {
                changes.Add(name, value);
            }
        }

        AddChange(ModeKey, Mode, original.Mode);
        AddChange(EndpointKey, Endpoint, original.Endpoint);
        AddChange(ModelKey, Model, original.Model);
        AddChange(ApiKeyKey, ApiKey, original.ApiKey);
        if (changes.Count == 0)
        {
            return;
        }

        var path = Path.Combine(directory, ".env");
        var exists = File.Exists(path);
        var content = exists ? File.ReadAllText(path) : "";
        var newline = content.Contains('\n') && !content.Contains("\r\n") ? "\n" : "\r\n";
        var removed = Assignment.Replace(content, match => changes.ContainsKey(match.Groups["key"].Value) ? "" : match.Value);
        var assignments = changes.Select(pair => $"{pair.Key}=\"{Escape(pair.Value)}\"");

        // Replace atomically so Compose cannot read a partially written secret.
        var temporary = Path.Combine(directory, $".env.{Guid.NewGuid():N}.tmp");
        try
        {
            var separator = removed.Length > 0 && !removed.EndsWith('\n') ? newline : "";
            File.WriteAllText(temporary, removed + separator + string.Join(newline, assignments) + newline);
            if (exists)
            {
                File.Replace(temporary, path, null);
            }
            else
            {
                File.Move(temporary, path);
            }
        }
        finally
        {
            File.Delete(temporary);
        }
    }

    private static bool IsLoopback(Uri address) => address.Host is "localhost" or "127.0.0.1" or "[::1]";

    private static string Escape(string value) =>
        value.Replace("\\", "\\\\").Replace("\"", "\\\"").Replace("$", "$$");
}
