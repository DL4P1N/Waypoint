using Waypoint.Core.Discord;

namespace Waypoint.Core.Tests;

/// <summary>/spent and /afford turn away an amount past a trillion dollars, the way they turn away a negative one.</summary>
public sealed partial class DiscordPhoneTests
{
    [Theory]
    [InlineData("spent")]
    [InlineData("afford")]
    public void A_huge_amount_in_a_command_gets_the_usual_problem_line(string name)
    {
        var worker = Worker(toDo: null, lists: null);

        var reply = worker.OnDiscordCommand(new SlashCommand(name, Options(("amount", "1e20"), ("what", "Made up yacht"))));

        Assert.True(reply.Private);
        Assert.Contains("Try an amount like", reply.Card.Description ?? reply.Card.Title);
        Assert.Empty(_database.GetOpenItems());
    }
}
