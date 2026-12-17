# The AI provider layer (T0, as built)

Note (2026-12-09): server mode and `src/Waypoint.Server` have since been retired, so the server parts below (T7, `WAYPOINT_AI*` on the server) no longer apply.

This is where the other AI tasks in `docs/design/ai-plan.md` plug in. Everything here is in `src/Waypoint.Core/Ai/`, namespace `Waypoint.Core.Ai`.

## The seam

- `IAiRunner { AiProviderKind Kind; Task<AiReply> RunAsync(AiRequest, CancellationToken) }`, exactly as in plan 3.1.
- `AiRequest(AiFeature Feature, string SystemPrompt, string Input, string Schema, AiSize Size)`.
- `AiReply(JsonElement Json, string Model, AiUsage? Usage)`. `Json` is the answer itself, already taken out of the provider's envelope.
- `AiUsage(long InputTokens, long OutputTokens)`. Input counts cached tokens too.
- `AiProviderKind`: `ClaudeCli`, `Anthropic`, `OpenAiCompatible`. They are stored as `claude-cli`, `anthropic` and `openai`, the same words as the server's `WAYPOINT_AI`.
- `AiFeature`, one per tick: `Ask`, `Money`, `Sessions`, `Notes`, `Study`, `Nudges`, `MorningPlan`, `WeeklyReview`.
- `AiSize`: `Quick` or `Writing`.
- A runner throws `AiInvalidReplyException` for a reply it couldn't use: not JSON, or no answer. The guard asks once more. Anything else it throws (a timeout, no sign-in, a refusal) is not asked again.
- `AiOffException` comes from `AiGate.Runner` when the gate is closed. `PlainProblem` shows its message: "AI is off for this. It can be turned on in Settings > AI."

## The gate

`AiGate(IPreferences, IAiRunnerFactory, clock)`. The worker makes one, as `WaypointWorker.Ai`, and every touchpoint uses that.

- `For(feature)` returns a runner, or null. Null means use the fallback. It reads the settings fresh on every call, so a change on the Settings page applies straight away. Calls through the runner it returns are added to the monthly token count.
- `Runner` is a runner to hand to code that takes one up front: `NoteWriter`, `StudyMaker` and `LocalNotesData`. Each call asks `For(request.Feature)`. When the gate is closed it throws `AiOffException`, which today's failure handling shows.
- `SharesBudgetNumbers` is true only when AI is on and "Share budget numbers" is ticked.

Where it's wired:

- `WaypointWorker` makes the gate and `AiSorter(Ai)`, which is the sorter and the nudge planner.
- `App.xaml.cs` passes `_worker.Ai.Runner` to the note writer and study maker.
- `NotesRoutes.cs` does the same with `server.Worker.Ai.Runner`, unless a test registers an `IAiRunner`.

`AiSorter` asks the gate for each capture:

- Break down, Make it smaller and Start with me ask for `Sessions`. See `AiSorter.FeatureFor`.
- Everything else asks for `Ask`, money included, because one call reads it all.
- Nudges ask for `Nudges`.
- A closed gate means the sorter declines and returns null. The capture stays pending and is not counted as a failure. The nudges wait for the next sync.

## The retry-once guard

`AiJson.RunAsync(runner, request, read, ct)`:

1. Checks the reply with `AiJson.Check(json, schema)`.
2. Reads it with the feature's parser.
3. On a problem, asks once more with "Your last reply wasn't valid: <problem>. Reply with only the JSON object." added to the input.
4. If that fails too, throws the parser's own error. A reply with no answer twice throws `AiInvalidReplyException`, which `PlainProblem` shows as "What came back couldn't be read."

`AiSorter`, `NoteWriter` and `StudyMaker` all go through it.

## Settings, keys and the switch-on

`AiSettings` is a record. `AiSettingsStore` loads and saves it in `preferences`. Every key starts with `ai.`, and sync must skip them all.

| Key | Holds |
| --- | --- |
| `ai.enabled` | The master switch, `true` or `false`. Unset means off. |
| `ai.provider` | `claude-cli`, `anthropic` or `openai`. |
| `ai.preset`, `ai.base_url` | The OpenAI-compatible preset and base URL. |
| `ai.model_quick`, `ai.model_writing` | The models. Unset means the provider's default. Writing falls back to Quick. |
| `ai.use.<feature>` | The ticks: `ask`, `money`, `sessions`, `notes`, `study`, `nudges`, `morning_plan`, `weekly_review`. Unset ticks use the defaults in `AiSettings.DefaultFeatures`. |
| `ai.share_budget` | "Share budget numbers with AI". |
| `ai.mcp.enabled`, `ai.mcp.writes`, `ai.mcp.balances` | The MCP switches, for T4. |
| `ai.rung.<base url>\|<model>` | The structured-output rung, 1 to 3. Use `GetRung` and `SetRung`, for T1. |
| `ai.usage.<yyyy-MM>.<provider>` | "sent received" tokens. Use `GetUsage` and `AddUsage`. The gate adds to it. |
| `ai.switch_on_checked` | Set once the switch-on has looked. |

`AiKeys(Func<string, ITokenStore>, dataDirectory)` keeps the keys in `ai-anthropic.key` and `ai-openai.key` in the data folder. It uses the same encrypted store as the Discord token (DPAPI on the PC).

- The OpenAI-compatible key is saved with its host. `OpenAiKeyFor(baseUrl)` gives it back only for that host, and only over https or to this PC.
- `SaveOpenAiKey` refuses a URL the key could never be sent to.
- There is no host-change clearing yet. T3 clears the key when the host changes by calling `RemoveOpenAiKey`.

`AiSwitchOn.RunOnce(database)` runs in the worker's constructor, on the PC and the server. It looks only once and records `ai.switch_on_checked`.

- If `ai.enabled` is unset and the database has a capture that went through the sorting queue, it writes:
  - `ai.enabled=true` and `ai.provider=claude-cli`;
  - every tick that ran before: Ask, Money, Sessions, Notes, Study and Nudges, since nudges ran after every sync;
  - `ai.share_budget=true`, because the sorter was always sent budget numbers.
- A new install is empty on its first start, so it stays off, even after it sorts captures later.

## Where the parallel tasks plug in

- **T1, the API providers:**
  - Return the new runners from `AiRunners.Create`, in the two `null` arms marked there. Read keys through `AiRunners.Keys`, and make clients with `AiRunners.Http`.
  - Use `AiTimeouts.For(size, local)` and `AiTimeouts.IsLocal(baseUrl)` for the time limits.
  - Put the schema subset checker in `AiJson.Check`. It checks only "is an object" today.
  - `SchemaLowering` and the ladder sit inside the OpenAI runner. Store the rung with `AiSettingsStore.SetRung`.
- **T2, the local parser:** call it where `AiSorter.SortAsync` returns null, which is the closed gate. That's in `CaptureService`, or in a sorter wrapper around `AiSorter`. `AiGate.For(AiFeature.Ask)` says which way to go.
- **T3, Settings > AI:**
  - Read and write with `AiSettingsStore.Load` and `AiSettingsStore.Save` on the page's `IPreferences`.
  - Keys go through `AiKeys`.
  - Test it builds a runner from the unsaved form with `new AiRunners(dataDirectory, keys).Create(formSettings)` and sends a tiny call through `AiJson.RunAsync`.
  - "This month" is `AiSettingsStore.GetUsage`.
- **T4, MCP:** reads `AiSettings.McpEnabled`, `McpWrites` and `McpBalances`. Nothing in MCP goes through the gate.
- **T5a, T5b and T5c, the fallbacks:**
  - Ask `WaypointWorker.Ai.For(feature)` before the AI path.
  - Leave out balances, accounts, safe to spend and recent spending from the sorter context unless `SharesBudgetNumbers` is true. This isn't done yet, and the owner's install has it ticked.
- **T7, server mode:** map `WAYPOINT_AI*` onto `AiSettings` in an `IPreferences` or `IAiRunnerFactory` for the server's gate. A new server database starts off until then.
