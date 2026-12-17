using System.Text.Json;

namespace Waypoint.Core.Tests;

/// <summary>A notice whose post went through but whose answer was lost is tried again without being posted twice.</summary>
public sealed partial class DiscordPhoneTests
{
    [Fact]
    public async Task A_notice_whose_answer_timed_out_is_tried_again_with_the_same_nonce_and_posted_once()
    {
        var worker = Worker(toDo: null, lists: null);
        _discord.LoseAnswers = 1;

        await worker.NotifyAsync("Made up deposit", "Added $12.00 to checking");

        var tries = _discord.Of(HttpMethod.Post).Where(post => post.Body.Contains("Made up deposit")).ToList();
        Assert.Equal(2, tries.Count);
        var nonces = tries.Select(post =>
        {
            using var body = JsonDocument.Parse(post.Body);
            Assert.True(body.RootElement.GetProperty("enforce_nonce").GetBoolean());
            return body.RootElement.GetProperty("nonce").GetString();
        }).ToList();
        Assert.NotNull(nonces[0]);
        Assert.Equal(nonces[0], nonces[1]);
        lock (_discord.MadeMessages)
        {
            Assert.Single(_discord.MadeMessages, made => made.Body.Contains("Made up deposit"));
        }

        Assert.DoesNotContain("Made up deposit", _pc.ShownCopy());
    }

    [Fact]
    public async Task Each_notice_has_its_own_nonce()
    {
        var worker = Worker(toDo: null, lists: null);

        await worker.NotifyAsync("Made up first", "One");
        await worker.NotifyAsync("Made up second", "Two");

        lock (_discord.MadeMessages)
        {
            Assert.Single(_discord.MadeMessages, made => made.Body.Contains("Made up first"));
            Assert.Single(_discord.MadeMessages, made => made.Body.Contains("Made up second"));
        }
    }
}
