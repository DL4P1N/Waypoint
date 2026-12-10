using System.Text.Json;
using System.Text.Json.Serialization;

namespace Waypoint.Core.Remote;

/// <summary>The JSON options the PC app uses when it writes its records out, such as to compare a page with the last one.</summary>
public static class RemoteJson
{
    public static readonly JsonSerializerOptions Options = new(JsonSerializerDefaults.Web)
    {
        Converters = { new JsonStringEnumConverter() },
    };
}

/// <summary>The money lines at the top of To do.</summary>
public sealed record SpendSummary(long? SafeToSpend, string? Attention, string? SafeToSpendReason = null);
