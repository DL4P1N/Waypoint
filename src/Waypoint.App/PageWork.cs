using System;
using System.Runtime.CompilerServices;
using System.Threading.Tasks;

namespace Waypoint.App;

/// <summary>
/// How a page reads and changes its data. Everything is on this PC's database, so every call runs straight away,
/// the same as calling it directly, and a problem is thrown straight away too. The pages go through it so their
/// changes and drawings read the same everywhere.
/// </summary>
internal sealed class PageWork
{
    /// <summary>The one every page uses.</summary>
    public static PageWork Local { get; } = new();

    private PageWork()
    {
    }

    public Task Run(Action work, [CallerMemberName] string what = "") => Run<object?>(() =>
    {
        work();
        return null;
    }, what);

    /// <summary>A change. It runs now and the task is already done.</summary>
    public Task<T> Run<T>(Func<T> work, [CallerMemberName] string what = "") => Task.FromResult(work());

    /// <summary>A read made the way a change is, such as one with a result to wait on.</summary>
    public Task<T> Read<T>(Func<T> read, [CallerMemberName] string what = "") => Task.FromResult(read());

    /// <summary>A change nothing waits on. A problem with it is shown the way one from a click is.</summary>
    public async void Fire(Action work, [CallerMemberName] string what = "") => await Run(work, what);

    /// <summary>Shows the page.</summary>
    public void Show(Action show, Action? again = null) => show();

    /// <summary>Shows the page after a change.</summary>
    public void ShowAfterChanges(string key, Action show, Action? again = null) => show();

    /// <summary>A read for setting the page up, such as which view was last open.</summary>
    public T Peek<T>(Func<T> read) => read();

    public void Peek(Action read) => read();
}
