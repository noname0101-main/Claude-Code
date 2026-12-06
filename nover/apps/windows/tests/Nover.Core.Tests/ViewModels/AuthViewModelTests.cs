using Nover.Core.Tests.Fakes;
using Nover.Core.ViewModels;

namespace Nover.Core.Tests.ViewModels;

public sealed class AuthViewModelTests
{
    private static Task<TestHost> SignedOutHost() =>
        TestHost.StartAsync(new FakeDaemon { State = TestData.State("disconnected", loggedIn: false) });

    [Fact]
    public async Task Login_validates_before_sending_anything()
    {
        await using var host = await SignedOutHost();
        await host.Ui.Run(() =>
        {
            host.Login.Email = "not-an-email";
            host.Login.Password = "short";
        });
        await host.Ui.Run(() => host.Login.SubmitCommand.ExecuteAsync(null));

        Assert.Empty(host.Daemon.RequestsFor("login"));
        Assert.True(await host.Ui.Get(() => host.Login.HasEmailError));
        Assert.True(await host.Ui.Get(() => host.Login.HasPasswordError));
        Assert.Equal("Enter a valid e-mail address.", await host.Ui.Get(() => host.Login.EmailError));
        Assert.Equal("The password must be at least 10 characters.", await host.Ui.Get(() => host.Login.PasswordError));
    }

    [Fact]
    public async Task Validation_messages_wait_for_the_first_submit()
    {
        await using var host = await SignedOutHost();
        await host.Ui.Run(() => host.Login.Email = "x");
        Assert.False(await host.Ui.Get(() => host.Login.HasEmailError));
    }

    [Fact]
    public async Task Wrong_password_shows_the_mapped_error()
    {
        await using var host = await SignedOutHost();
        await host.Ui.Run(() =>
        {
            host.Login.Email = "user@example.com";
            host.Login.Password = "wrong-password-1";
        });
        await host.Ui.Run(() => host.Login.SubmitCommand.ExecuteAsync(null));

        Assert.Single(host.Daemon.RequestsFor("login"));
        Assert.Equal("The e-mail address or password is not correct.", await host.Ui.Get(() => host.Login.ErrorMessage));
        Assert.Equal(AppMode.SignedOut, await host.Ui.Get(() => host.Shell.Mode));
        Assert.DoesNotContain("wrong-password-1", host.Log.All);
    }

    [Fact]
    public async Task Successful_login_switches_to_the_dashboard_and_clears_the_password()
    {
        await using var host = await SignedOutHost();
        await host.Ui.Run(() =>
        {
            host.Login.Email = "  user@example.com ";
            host.Login.Password = host.Daemon.ValidPassword;
        });
        await host.Ui.Run(() => host.Login.SubmitCommand.ExecuteAsync(null));

        var sent = host.Daemon.RequestsFor("login").Single().Params!;
        Assert.Equal("user@example.com", sent["email"]!.GetValue<string>());
        await host.WaitFor(() => host.Shell.Mode == AppMode.SignedIn, "signed in");
        Assert.Equal("", await host.Ui.Get(() => host.Login.Password));
        Assert.True(await host.Ui.Get(() => host.Shell.IsDashboardSelected));
        await host.WaitFor(() => host.Session.Servers.Count == 5, "servers loaded after login");
        Assert.DoesNotContain(host.Daemon.ValidPassword, host.Log.All);
    }

    [Fact]
    public async Task Login_button_is_disabled_while_signing_in()
    {
        await using var host = await SignedOutHost();
        var release = new TaskCompletionSource();
        host.Daemon.OnAsync("login", async _ =>
        {
            await release.Task;
            return FakeReply.Error("rate_limited", "slow down");
        });
        await host.Ui.Run(() =>
        {
            host.Login.Email = "user@example.com";
            host.Login.Password = "0123456789";
        });

        var submit = host.Ui.Run(() => host.Login.SubmitCommand.ExecuteAsync(null));
        await host.Daemon.WaitForRequestAsync("login");
        Assert.False(await host.Ui.Get(() => host.Login.CanSubmit));
        Assert.True(await host.Ui.Get(() => host.Login.IsBusy));
        release.SetResult();
        await submit;
        Assert.True(await host.Ui.Get(() => host.Login.CanSubmit));
        Assert.Equal("Too many attempts. Wait a moment and try again.", await host.Ui.Get(() => host.Login.ErrorMessage));
    }

    [Theory]
    [InlineData("123456789", "The password must be at least 10 characters.")]
    [InlineData("", "Enter a password.")]
    public async Task Register_requires_10_to_128_characters(string password, string message)
    {
        await using var host = await SignedOutHost();
        await host.Ui.Run(() =>
        {
            host.Register.Email = "new@example.com";
            host.Register.Password = password;
            host.Register.ConfirmPassword = password;
        });
        await host.Ui.Run(() => host.Register.SubmitCommand.ExecuteAsync(null));
        Assert.Equal(message, await host.Ui.Get(() => host.Register.PasswordError));
        Assert.Empty(host.Daemon.RequestsFor("register"));
    }

    [Fact]
    public async Task Register_rejects_129_characters_and_mismatched_confirmation()
    {
        await using var host = await SignedOutHost();
        await host.Ui.Run(() =>
        {
            host.Register.Email = "new@example.com";
            host.Register.Password = new string('a', 129);
            host.Register.ConfirmPassword = "different";
        });
        await host.Ui.Run(() => host.Register.SubmitCommand.ExecuteAsync(null));
        Assert.Equal("The password can be at most 128 characters.", await host.Ui.Get(() => host.Register.PasswordError));
        Assert.Equal("The passwords do not match.", await host.Ui.Get(() => host.Register.ConfirmError));
        Assert.Empty(host.Daemon.RequestsFor("register"));
    }

    [Fact]
    public async Task Register_sends_and_maps_email_taken()
    {
        await using var host = await SignedOutHost();
        host.Daemon.Fail("register", "email_taken", "taken");
        await host.Ui.Run(() =>
        {
            host.Register.Email = "new@example.com";
            host.Register.Password = new string('a', 128);
            host.Register.ConfirmPassword = new string('a', 128);
        });
        await host.Ui.Run(() => host.Register.SubmitCommand.ExecuteAsync(null));
        Assert.Single(host.Daemon.RequestsFor("register"));
        Assert.Equal("An account with this e-mail address already exists.", await host.Ui.Get(() => host.Register.ErrorMessage));
    }

    [Fact]
    public async Task Password_reset_goes_from_e_mail_to_code_to_sign_in()
    {
        await using var host = await SignedOutHost();
        await host.Ui.Run(() =>
        {
            host.Login.Email = "user@example.com";
            host.Login.ShowPasswordResetCommand.Execute(null);
        });
        Assert.True(await host.Ui.Get(() => host.Shell.IsPasswordResetVisible));
        Assert.Equal("user@example.com", await host.Ui.Get(() => host.PasswordReset.Email));

        await host.Ui.Run(() => host.PasswordReset.SubmitCommand.ExecuteAsync(null));
        Assert.Equal("{\"email\":\"user@example.com\"}", host.Daemon.RequestsFor("password_reset_request").Single().Params!.ToJsonString());
        Assert.True(await host.Ui.Get(() => host.PasswordReset.IsCodeStep));
        Assert.Contains("user@example.com", await host.Ui.Get(() => host.PasswordReset.InfoMessage));

        // Wrong length: nothing is sent.
        await host.Ui.Run(() =>
        {
            host.PasswordReset.Code = "12345";
            host.PasswordReset.NewPassword = "brand-new-password";
            host.PasswordReset.ConfirmPassword = "brand-new-password";
        });
        await host.Ui.Run(() => host.PasswordReset.SubmitCommand.ExecuteAsync(null));
        Assert.Equal("The code has 10 characters.", await host.Ui.Get(() => host.PasswordReset.CodeError));
        Assert.Empty(host.Daemon.RequestsFor("password_reset_confirm"));

        // Wrong code: noverd says invalid_code.
        await host.Ui.Run(() => host.PasswordReset.Code = "ZZZZZ99999");
        await host.Ui.Run(() => host.PasswordReset.SubmitCommand.ExecuteAsync(null));
        Assert.Equal("The code is not correct or has expired.", await host.Ui.Get(() => host.PasswordReset.ErrorMessage));

        // Right code, typed with a space as in the e-mail.
        await host.Ui.Run(() => host.PasswordReset.Code = "ABCDE 12345");
        await host.Ui.Run(() => host.PasswordReset.SubmitCommand.ExecuteAsync(null));
        var confirm = host.Daemon.RequestsFor("password_reset_confirm").Last().Params!;
        Assert.Equal("ABCDE12345", confirm["code"]!.GetValue<string>());
        Assert.Equal("brand-new-password", confirm["new_password"]!.GetValue<string>());

        Assert.True(await host.Ui.Get(() => host.Shell.IsLoginVisible));
        Assert.Equal("user@example.com", await host.Ui.Get(() => host.Login.Email));
        Assert.Equal("Your password was changed. Sign in with the new password.", await host.Ui.Get(() => host.Login.InfoMessage));
        Assert.Equal("", await host.Ui.Get(() => host.PasswordReset.NewPassword));
        Assert.DoesNotContain("brand-new-password", host.Log.All);
        Assert.DoesNotContain("ABCDE12345", host.Log.All);
    }

    [Fact]
    public async Task Switching_forms_carries_the_email_and_drops_passwords()
    {
        await using var host = await SignedOutHost();
        await host.Ui.Run(() =>
        {
            host.Login.Email = "me@example.com";
            host.Login.Password = "typed-password";
            host.Login.ShowRegisterCommand.Execute(null);
        });
        Assert.True(await host.Ui.Get(() => host.Shell.IsRegisterVisible));
        Assert.Equal("me@example.com", await host.Ui.Get(() => host.Register.Email));
        Assert.Equal("", await host.Ui.Get(() => host.Login.Password));
    }

    [Fact]
    public async Task Settings_can_be_opened_from_the_sign_in_screen_but_other_pages_cannot()
    {
        await using var host = await SignedOutHost();
        await host.Ui.Run(() => host.Shell.ShowServersCommand.Execute(null));
        Assert.True(await host.Ui.Get(() => host.Shell.IsLoginVisible));
        Assert.False(await host.Ui.Get(() => host.Shell.IsWorkspaceVisible));

        await host.Ui.Run(() => host.Shell.ShowSettingsCommand.Execute(null));
        Assert.True(await host.Ui.Get(() => host.Shell.IsSignedOutSettings));
        Assert.True(await host.Ui.Get(() => host.Shell.IsWorkspaceVisible));
        Assert.False(await host.Ui.Get(() => host.Shell.IsAuthVisible));
        Assert.False(await host.Ui.Get(() => host.Shell.IsLoginVisible));
        Assert.True(await host.Ui.Get(() => host.Settings.HasDaemonSettings));

        await host.Ui.Run(() => host.Shell.BackToSignInCommand.Execute(null));
        Assert.True(await host.Ui.Get(() => host.Shell.IsLoginVisible));
        Assert.False(await host.Ui.Get(() => host.Shell.IsWorkspaceVisible));
    }

    [Fact]
    public async Task Signing_in_starts_on_the_dashboard_even_from_settings()
    {
        await using var host = await SignedOutHost();
        await host.Ui.Run(() => host.Shell.ShowSettingsCommand.Execute(null));
        await host.Daemon.PushStateAsync(TestData.State("disconnected", loggedIn: true));
        await host.WaitFor(() => host.Shell.Mode == AppMode.SignedIn, "signed in");
        Assert.True(await host.Ui.Get(() => host.Shell.IsDashboardSelected));
        Assert.False(await host.Ui.Get(() => host.Shell.IsSignedOutSettings));
        Assert.True(await host.Ui.Get(() => host.Shell.IsWorkspaceVisible));
    }

    [Fact]
    public async Task Settings_are_not_reachable_without_the_service()
    {
        await using var host = await TestHost.StartAsync(new FakeDaemon { Running = false }, waitReady: false);
        await host.WaitFor(() => host.Shell.Mode == AppMode.ServiceUnavailable, "unavailable");
        await host.Ui.Run(() => host.Shell.ShowSettingsCommand.Execute(null));
        Assert.False(await host.Ui.Get(() => host.Shell.IsWorkspaceVisible));
        Assert.True(await host.Ui.Get(() => host.Shell.IsDashboardSelected));
    }
}
