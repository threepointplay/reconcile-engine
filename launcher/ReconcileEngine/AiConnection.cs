using System.Net.Http.Headers;
using System.Net.Http.Json;
using System.Text.Json;

namespace ReconcileEngine;

internal static class AiConnection
{
    public static async Task TestAsync(HttpClient http, AiSettings settings, CancellationToken cancellation)
    {
        var endpoint = settings.ValidateLive();
        using var deadline = CancellationTokenSource.CreateLinkedTokenSource(cancellation);
        deadline.CancelAfter(settings.ConnectionTimeout());

        // Exercise structured Chat Completions with a fixed synthetic candidate.
        using var request = new HttpRequestMessage(HttpMethod.Post, endpoint)
        {
            Content = JsonContent.Create(new
            {
                model = settings.Model,
                messages = new[]
                {
                    new { role = "system", content = "Return the alias of the supplied exact-match candidate." },
                    new { role = "user", content = """{"candidates":[{"alias":"test-1","evidence":"EXACT","edges":1,"maximumLagDays":0}]}""" },
                },
                response_format = new
                {
                    type = "json_schema",
                    json_schema = new
                    {
                        name = "connection_test",
                        strict = true,
                        schema = new
                        {
                            type = "object",
                            additionalProperties = false,
                            required = new[] { "alias" },
                            properties = new { alias = new { type = "string", @enum = new[] { "test-1" } } },
                        },
                    },
                },
                max_completion_tokens = 700,
                temperature = 0,
            }),
        };
        request.Headers.UserAgent.ParseAdd("ReconcileEngine/4.1.1");
        if (settings.ApiKey.Length > 0)
        {
            request.Headers.Authorization = new AuthenticationHeaderValue("Bearer", settings.ApiKey);
        }

        try
        {
            using var response = await http.SendAsync(request, deadline.Token);
            if (!response.IsSuccessStatusCode)
            {
                throw new InvalidOperationException($"The provider returned HTTP {(int)response.StatusCode}. Check the endpoint, model and API key.");
            }

            if (IsExpectedCompletion(await response.Content.ReadAsByteArrayAsync(deadline.Token)))
            {
                return;
            }
        }
        catch (Exception exception) when (exception is HttpRequestException or IOException
            || (exception is OperationCanceledException && !cancellation.IsCancellationRequested))
        {
            throw new InvalidOperationException("The provider could not be reached or timed out.");
        }

        throw new InvalidOperationException("The provider did not return the expected structured response.");
    }

    private static bool IsExpectedCompletion(byte[] body)
    {
        try
        {
            using var envelope = JsonDocument.Parse(body);
            var choices = envelope.RootElement.GetProperty("choices");
            if (choices.GetArrayLength() != 1 || choices[0].GetProperty("finish_reason").GetString() != "stop")
            {
                return false;
            }

            using var completion = JsonDocument.Parse(choices[0].GetProperty("message").GetProperty("content").GetString() ?? "");
            return completion.RootElement.GetProperty("alias").GetString() == "test-1";
        }
        catch (Exception exception) when (exception is JsonException or KeyNotFoundException or InvalidOperationException)
        {
            // Provider-controlled text is never displayed in the launcher.
            return false;
        }
    }
}
