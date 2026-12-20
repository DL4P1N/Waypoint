using System.Buffers.Binary;
using System.Text;
using System.Text.Json;
using System.Text.Json.Nodes;

namespace Waypoint.Core.Sync.Net;

/// <summary>Why reading messages stopped (sync/vectors/session/framing.json). Anything but Clean or Incomplete closes the session.</summary>
public enum FrameEnd
{
    /// <summary>A whole message was read. Not an end.</summary>
    Message,

    /// <summary>The other side closed between messages.</summary>
    Clean,

    /// <summary>The other side closed in the middle of a message.</summary>
    Incomplete,
    TooLong,
    BadText,
    BadJson,
    NoType,
}

/// <summary>One read: a message and its type, or why there isn't one.</summary>
public readonly record struct Frame(FrameEnd End, JsonObject? Message, string? Type)
{
    public static Frame Ended(FrameEnd end) => new(end, null, null);
}

/// <summary>
/// Message framing (docs/design/sync-design.md 2.1): a 4-byte big-endian length, then that many bytes of UTF-8 JSON, an object
/// with a text type. The length is checked before anything else is read.
/// </summary>
public static class SyncFrames
{
    public const int MaxBytes = 8 * 1024 * 1024;

    /// <summary>The longest message taken before login. A real pair or hello is well under 1 KiB.</summary>
    public const int MaxLoginBytes = 64 * 1024;

    private static readonly UTF8Encoding StrictUtf8 = new(encoderShouldEmitUTF8Identifier: false, throwOnInvalidBytes: true);

    /// <summary>The exact bytes of one message.</summary>
    public static byte[] Encode(string json)
    {
        var body = StrictUtf8.GetBytes(json);
        if (body.Length > MaxBytes)
        {
            throw new ArgumentException("A message can be at most 8 MiB.", nameof(json));
        }

        var frame = new byte[4 + body.Length];
        BinaryPrimitives.WriteInt32BigEndian(frame, body.Length);
        body.CopyTo(frame, 4);
        return frame;
    }

    public static byte[] Encode(JsonObject message) => Encode(message.ToJsonString());

    public static async Task WriteAsync(Stream stream, JsonObject message, CancellationToken cancel)
    {
        await stream.WriteAsync(Encode(message), cancel).ConfigureAwait(false);
        await stream.FlushAsync(cancel).ConfigureAwait(false);
    }

    /// <summary>Reads the next message. Throws only when <paramref name="cancel"/> fires or the stream breaks.</summary>
    /// <param name="maxBytes">The longest message to take: less than <see cref="MaxBytes"/> before login.</param>
    public static async Task<Frame> ReadAsync(Stream stream, CancellationToken cancel, int maxBytes = MaxBytes)
    {
        var head = new byte[4];
        var got = await FillAsync(stream, head, cancel).ConfigureAwait(false);
        if (got == 0)
        {
            return Frame.Ended(FrameEnd.Clean);
        }

        if (got < head.Length)
        {
            return Frame.Ended(FrameEnd.Incomplete);
        }

        var length = BinaryPrimitives.ReadUInt32BigEndian(head);
        if (length > maxBytes)
        {
            return Frame.Ended(FrameEnd.TooLong);
        }

        var body = new byte[length];
        if (await FillAsync(stream, body, cancel).ConfigureAwait(false) < body.Length)
        {
            return Frame.Ended(FrameEnd.Incomplete);
        }

        return Decode(body);
    }

    /// <summary>A whole message's bytes to the message, or why they aren't one.</summary>
    public static Frame Decode(byte[] body)
    {
        string text;
        try
        {
            text = StrictUtf8.GetString(body);
        }
        catch (DecoderFallbackException)
        {
            return Frame.Ended(FrameEnd.BadText);
        }

        JsonObject message;
        try
        {
            if (JsonNode.Parse(text, documentOptions: new JsonDocumentOptions { AllowTrailingCommas = false, CommentHandling = JsonCommentHandling.Disallow })
                is not JsonObject parsed)
            {
                return Frame.Ended(FrameEnd.BadJson);
            }

            // Reading every value now turns a repeated key or bad nesting into badJson here, not a crash later.
            _ = parsed.Count;
            foreach (var _ in parsed)
            {
            }

            message = parsed;
        }
        catch (Exception exception) when (exception is JsonException or ArgumentException or InvalidOperationException)
        {
            return Frame.Ended(FrameEnd.BadJson);
        }

        return message["type"] is JsonValue type && type.TryGetValue<string>(out var name)
            ? new Frame(FrameEnd.Message, message, name)
            : Frame.Ended(FrameEnd.NoType);
    }

    private static async Task<int> FillAsync(Stream stream, byte[] buffer, CancellationToken cancel)
    {
        var at = 0;
        while (at < buffer.Length)
        {
            var read = await stream.ReadAsync(buffer.AsMemory(at), cancel).ConfigureAwait(false);
            if (read == 0)
            {
                break;
            }

            at += read;
        }

        return at;
    }
}
