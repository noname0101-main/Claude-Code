using Nover.Core.Ipc;
using Nover.Core.Tests.Fakes;
using Nover.Core.ViewModels;

namespace Nover.Core.Tests.Ipc;

/// <summary>
/// The check that runs after connecting to \\.\pipe\nover-daemon and before the
/// first request (and so before an e-mail or password is sent).
/// </summary>
public sealed class PipeServerPolicyTests
{
    private const string LocalSystem = PipeServerPolicy.LocalSystemSid;
    private const string Admins = PipeServerPolicy.AdministratorsSid;
    private const string User = "S-1-5-21-1111111111-2222222222-3333333333-1001";
    private const string Installed = @"C:\Program Files\NOVER\noverd.exe";

    [Fact]
    public void LocalSystem_server_is_trusted() =>
        Assert.Null(PipeServerPolicy.Evaluate(
            new PipeServerFacts { ProcessId = 812, SessionId = 0, ProcessUserSid = LocalSystem, PipeOwnerSid = LocalSystem },
            expectedImagePath: null));

    [Fact]
    public void Server_running_as_the_user_is_refused_even_with_a_system_owned_pipe() =>
        Assert.NotNull(PipeServerPolicy.Evaluate(
            new PipeServerFacts { ProcessId = 4242, SessionId = 1, ProcessUserSid = User, PipeOwnerSid = LocalSystem },
            null));

    [Fact]
    public void Administrator_token_is_not_enough_when_the_token_is_readable() =>
        Assert.NotNull(PipeServerPolicy.Evaluate(
            new PipeServerFacts { ProcessId = 4242, SessionId = 0, ProcessUserSid = Admins, PipeOwnerSid = Admins },
            null));

    [Fact]
    public void Unknown_server_process_is_refused() =>
        Assert.NotNull(PipeServerPolicy.Evaluate(new PipeServerFacts { PipeOwnerSid = LocalSystem, SessionId = 0 }, null));

    [Theory]
    [InlineData(LocalSystem, 0u, true)]
    [InlineData(Admins, 0u, true)]
    [InlineData(User, 0u, false)]     // a standard user's scheduled task in session 0
    [InlineData(LocalSystem, 1u, false)]   // not a service
    [InlineData(null, 0u, false)]     // owner unreadable
    public void Without_access_to_the_token_the_pipe_owner_and_session_decide(string? owner, uint session, bool trusted)
    {
        var facts = new PipeServerFacts { ProcessId = 812, SessionId = session, PipeOwnerSid = owner, ProcessAccessDenied = true };
        Assert.Equal(trusted, PipeServerPolicy.Evaluate(facts, null) is null);
    }

    [Fact]
    public void Unreadable_token_for_another_reason_is_refused() =>
        Assert.NotNull(PipeServerPolicy.Evaluate(
            new PipeServerFacts { ProcessId = 812, SessionId = 0, PipeOwnerSid = LocalSystem, ProcessAccessDenied = false },
            null));

    [Fact]
    public void Installed_service_must_be_the_installed_noverd()
    {
        var facts = new PipeServerFacts { ProcessId = 812, SessionId = 0, ProcessUserSid = LocalSystem, PipeOwnerSid = LocalSystem };
        Assert.Null(PipeServerPolicy.Evaluate(facts with { ImagePath = Installed }, Installed));
        Assert.NotNull(PipeServerPolicy.Evaluate(facts with { ImagePath = @"C:\Users\me\AppData\Local\Temp\noverd.exe" }, Installed));
        // Image path not readable (normal for a standard user): the account check above decides.
        Assert.Null(PipeServerPolicy.Evaluate(facts, Installed));
    }

    [Fact]
    public async Task Untrusted_server_gets_no_request_and_shows_its_own_state()
    {
        var daemon = new FakeDaemon { Untrusted = true };
        await using var host = await TestHost.StartAsync(daemon, waitReady: false);

        await host.WaitFor(() => host.Shell.Mode == AppMode.ServiceUnavailable, "refused");
        Assert.Equal("The NOVER service could not be verified", await host.Ui.Get(() => host.Shell.ServiceProblemTitle));
        Assert.Empty(daemon.Requests);
        Assert.Contains("does not run as LocalSystem", host.Log.All);
        Assert.False(await host.Ui.Get(() => host.Shell.IsLoginVisible));
    }
}
