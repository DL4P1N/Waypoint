using System.Diagnostics;
using System.Text;
using System.Text.Json;

namespace Waypoint.Core.Ai;

/// <summary>
/// The Claude plan, through <c>claude -p</c>: Haiku at low effort by default, no tools, and with API keys taken out of
/// the environment so the signed-in Claude plan is used and nothing is billed to a key. Waypoint never sees the
/// sign-in, which Claude Code keeps itself.
/// </summary>
/// <param name="workingDirectory">Where the CLI runs: the data folder.</param>
/// <param name="quickModel">The model for Quick calls. Null means <see cref="Model"/>.</param>
/// <param name="writingModel">The model for Writing calls. Null means the Quick model.</param>
/// <param name="timeout">One limit for every call, in place of <see cref="AiTimeouts"/>.</param>
public sealed class ClaudeCliRunner(string workingDirectory, string? quickModel = null, string? writingModel = null, TimeSpan? timeout = null) : IAiRunner
{
    /// <summary>The model when none is chosen, for Quick and Writing alike.</summary>
    public const string Model = "claude-haiku-5-5";

    // Removed so the CLI always uses the signed-in plan and can't bill an API key. CLAUDE_CODE_OAUTH_TOKEN, from
    // claude setup-token, is that plan's sign-in, so it stays.
    private static readonly string[] ClearedEnvironmentVariables =
    [
        "ANTHROPIC_API_KEY",
        "ANTHROPIC_AUTH_TOKEN",
        "CLAUDECODE",
        "CLAUDE_CODE_ENTRYPOINT",
    ];

    public AiProviderKind Kind => AiProviderKind.ClaudeCli;

    /// <summary>The model a call of <paramref name="size"/> uses.</summary>
    public string ModelFor(AiSize size)
    {
        var quick = string.IsNullOrWhiteSpace(quickModel) ? Model : quickModel.Trim();
        return size == AiSize.Writing && !string.IsNullOrWhiteSpace(writingModel) ? writingModel.Trim() : quick;
    }

    public async Task<AiReply> RunAsync(AiRequest request, CancellationToken cancellationToken)
    {
        var model = ModelFor(request.Size);
        var limit = timeout ?? AiTimeouts.For(request.Size, local: false);
        var output = await ClaudeCliProcess.RunAsync(CreateStartInfo(request.SystemPrompt, request.Schema, model), request.Input, limit, cancellationToken);
        return ReadReply(output, model);
    }

    /// <summary>
    /// The CLI's JSON output as a reply. Errors it reports throw with its message, as before. Output with no structured
    /// answer throws <see cref="AiInvalidReplyException"/>, so it's asked once more.
    /// </summary>
    public static AiReply ReadReply(string output, string model = Model)
    {
        var structured = ReadStructured(output) ?? throw new AiInvalidReplyException("there was no JSON answer");
        return new AiReply(structured, model, ReadUsage(output));
    }

    /// <summary>The structured answer from the CLI's JSON output, or null if it finished without one. Reported errors throw.</summary>
    public static JsonElement? ReadStructured(string json)
    {
        using var document = JsonDocument.Parse(json);
        var root = document.RootElement;

        if (root.TryGetProperty("is_error", out var isError) && isError.ValueKind == JsonValueKind.True)
        {
            var message = root.TryGetProperty("result", out var result) ? result.GetString() : null;
            throw new InvalidOperationException(message ?? "Claude Code reported an error.");
        }

        return root.TryGetProperty("structured_output", out var structured) && structured.ValueKind == JsonValueKind.Object
            ? structured.Clone()
            : null;
    }

    /// <summary>The tokens the CLI says it used, cached ones counted as sent. Null if it didn't say.</summary>
    private static AiUsage? ReadUsage(string json)
    {
        using var document = JsonDocument.Parse(json);
        if (!document.RootElement.TryGetProperty("usage", out var usage) || usage.ValueKind != JsonValueKind.Object)
        {
            return null;
        }

        var sent = Count(usage, "input_tokens") + Count(usage, "cache_creation_input_tokens") + Count(usage, "cache_read_input_tokens");
        return new AiUsage(sent, Count(usage, "output_tokens"));
    }

    private static long Count(JsonElement usage, string name) =>
        usage.TryGetProperty(name, out var value) && value.ValueKind == JsonValueKind.Number && value.TryGetInt64(out var count) ? count : 0;

    /// <summary>The arguments and environment for one call, kept apart so tests can check them without running anything.</summary>
    public ProcessStartInfo CreateStartInfo(string systemPrompt, string schema) => CreateStartInfo(systemPrompt, schema, ModelFor(AiSize.Quick));

    public ProcessStartInfo CreateStartInfo(string systemPrompt, string schema, string model)
    {
        // npm's claude.cmd is started through node, so the arguments below reach Claude Code whole.
        var startInfo = Platform.ClaudeCliPath.Command().StartInfo();
        startInfo.WorkingDirectory = workingDirectory;
        startInfo.CreateNoWindow = true;
        startInfo.UseShellExecute = false;
        startInfo.RedirectStandardInput = true;
        startInfo.RedirectStandardOutput = true;
        startInfo.RedirectStandardError = true;
        startInfo.StandardInputEncoding = new UTF8Encoding(encoderShouldEmitUTF8Identifier: false);
        startInfo.StandardOutputEncoding = Encoding.UTF8;
        startInfo.StandardErrorEncoding = Encoding.UTF8;

        foreach (var argument in new[]
        {
            "-p",
            "--model", model,
            "--effort", "low",
            "--tools", "",
            "--setting-sources", "",
            "--strict-mcp-config",
            "--no-session-persistence",
            "--output-format", "json",
            "--system-prompt", systemPrompt,
            "--json-schema", schema,
        })
        {
            startInfo.ArgumentList.Add(argument);
        }

        foreach (var name in ClearedEnvironmentVariables)
        {
            startInfo.Environment.Remove(name);
        }

        return startInfo;
    }
}
