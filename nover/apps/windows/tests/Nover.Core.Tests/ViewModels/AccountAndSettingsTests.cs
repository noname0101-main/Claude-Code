using Nover.Core.Abstractions;
using Nover.Core.Presentation;
using Nover.Core.Tests.Fakes;
using Nover.Core.ViewModels;

namespace Nover.Core.Tests.ViewModels;

public sealed class AccountViewModelTests
{
    [Fact]
    public async Task Shows_subscription_and_devices_from_the_api()
    {
        await using var host = await TestHost.StartAsync();
        await host.Ui.Run(() => host.Shell.ShowAccountCommand.Execute(null));
        await host.WaitFor(() => host.Account.DevicesLoaded, "devices loaded");

        Assert.Equal("user@example.com", await host.Ui.Get(() => host.Account.Email));
        Assert.Equal("Verified", await host.Ui.Get(() => host.Account.EmailStatusText));
        Assert.Equal("Active", await host.Ui.Get(() => host.Account.SubscriptionText));
        Assert.Equal(ColorToken.Success, await host.Ui.Get(() => host.Account.SubscriptionColor));
        Assert.Equal("Standard", await host.Ui.Get(() => host.Account.PlanText));
        Assert.Equal("Renews", await host.Ui.Get(() => host.Account.PeriodEndCaption));
        Assert.Equal("2 of 5 devices", await host.Ui.Get(() => host.Account.DevicesSummary));

        var devices = await host.Ui.Get(() => host.Account.Devices.Select(d => (d.Id, d.IsThisDevice, d.CanRemove, d.PlatformText)).ToList());
        Assert.Equal(("dev-this", true, false, "Windows"), devices[0]);
        Assert.Equal(("dev-phone", false, true, "Android"), devices[1]);
    }

    [Theory]
    [InlineData("https://api.example.com", "https://api.example.com/konto/")]
    [InlineData("https://api.example.com/", "https://api.example.com/konto/")]
    [InlineData(" https://api.example.com:8443 ", "https://api.example.com:8443/konto/")]
    [InlineData("http://api.example.com", null)]
    [InlineData("https://user@api.example.com", null)]
    [InlineData("https://api.example.com/?x=1", null)]
    [InlineData("not a url", null)]
    [InlineData("", null)]
    [InlineData(null, null)]
    public void Account_page_is_on_the_api_address_over_https(string? apiBase, string? expected)
    {
        Assert.Equal(expected, AccountViewModel.AccountPageFor(apiBase)?.AbsoluteUri);
    }

    [Theory]
    [InlineData("expired", "Expired", ColorToken.Danger)]
    [InlineData("canceled", "Cancelled", ColorToken.Warning)]
    [InlineData("none", "No subscription", ColorToken.TextSecondary)]
    public async Task Subscription_status_is_mapped(string status, string text, ColorToken color)
    {
        var daemon = new FakeDaemon { Account = TestData.Account(status: status) };
        await using var host = await TestHost.StartAsync(daemon);
        Assert.Equal(text, await host.Ui.Get(() => host.Account.SubscriptionText));
        Assert.Equal(color, await host.Ui.Get(() => host.Account.SubscriptionColor));
    }

    [Fact]
    public async Task Removing_a_device_asks_first_and_calls_device_remove()
    {
        await using var host = await TestHost.StartAsync();
        await host.Ui.Run(() => host.Account.LoadCommand.ExecuteAsync(null));
        var phone = await host.Ui.Get(() => host.Account.Devices.Single(d => d.Id == "dev-phone"));

        host.Dialogs.Answer = false;
        await host.Ui.Run(() => phone.RemoveCommand.ExecuteAsync(null));
        Assert.Empty(host.Daemon.RequestsFor("device_remove"));

        host.Dialogs.Answer = true;
        await host.Ui.Run(() => phone.RemoveCommand.ExecuteAsync(null));
        Assert.Equal("{\"id\":\"dev-phone\"}", host.Daemon.RequestsFor("device_remove").Single().Params!.ToJsonString());
        Assert.DoesNotContain(await host.Ui.Get(() => host.Account.Devices.Select(d => d.Id).ToList()), id => id == "dev-phone");
    }

    [Fact]
    public async Task This_computer_cannot_be_removed_from_the_list()
    {
        await using var host = await TestHost.StartAsync();
        await host.Ui.Run(() => host.Account.LoadCommand.ExecuteAsync(null));
        var self = await host.Ui.Get(() => host.Account.Devices.Single(d => d.IsThisDevice));
        Assert.False(await host.Ui.Get(() => self.RemoveCommand.CanExecute(null)));
    }

    [Fact]
    public async Task Sign_out_confirms_then_logs_out()
    {
        await using var host = await TestHost.StartAsync();
        await host.Ui.Run(() => host.Account.SignOutCommand.ExecuteAsync(null));
        Assert.Single(host.Daemon.RequestsFor("logout"));
        await host.WaitFor(() => host.Shell.Mode == AppMode.SignedOut, "signed out");
        Assert.Equal("—", await host.Ui.Get(() => host.Account.Email));
    }

    [Fact]
    public async Task Api_errors_are_shown_without_inventing_data()
    {
        await using var host = await TestHost.StartAsync();
        host.Daemon.Fail("devices", "unavailable", "API unreachable");
        await host.Ui.Run(() => host.Account.LoadCommand.ExecuteAsync(null));
        Assert.True(await host.Ui.Get(() => host.Account.HasError));
        Assert.Empty(await host.Ui.Get(() => host.Account.Devices.ToList()));
        Assert.False(await host.Ui.Get(() => host.Account.DevicesLoaded));
    }
}

public sealed class SettingsViewModelTests
{
    [Fact]
    public async Task Shows_noverd_settings()
    {
        var daemon = new FakeDaemon { Settings = TestData.Settings(killSwitch: true) };
        await using var host = await TestHost.StartAsync(daemon);
        Assert.True(await host.Ui.Get(() => host.Settings.HasDaemonSettings));
        Assert.True(await host.Ui.Get(() => host.Settings.KillSwitch));
        Assert.True(await host.Ui.Get(() => host.Settings.AllowLan));
        Assert.False(await host.Ui.Get(() => host.Settings.AutoConnect));
        Assert.True(await host.Ui.Get(() => host.Settings.UseNoverDns));
    }

    [Fact]
    public async Task Each_toggle_sends_only_its_own_field()
    {
        await using var host = await TestHost.StartAsync();
        await host.Ui.Run(() => host.Settings.KillSwitch = true);
        await host.Daemon.WaitForRequestAsync("settings_set");
        await host.Ui.Run(() => host.Settings.AutoConnect = true);
        await host.WaitFor(() => host.Daemon.RequestsFor("settings_set").Count() == 2, "two saves");

        var sent = host.Daemon.RequestsFor("settings_set").Select(r => r.Params!.ToJsonString()).ToList();
        Assert.Equal(new[] { "{\"kill_switch\":true}", "{\"auto_connect\":true}" }, sent);
    }

    [Fact]
    public async Task Settings_events_update_the_switches_without_echoing_back()
    {
        await using var host = await TestHost.StartAsync();
        await host.Daemon.PushAsync("settings", TestData.Settings(killSwitch: true));
        await host.WaitFor(() => host.Settings.KillSwitch, "kill switch on");
        await host.Ui.Drain();
        Assert.Empty(host.Daemon.RequestsFor("settings_set"));
    }

    [Fact]
    public async Task Rejected_change_is_reverted_to_what_noverd_has()
    {
        await using var host = await TestHost.StartAsync();
        host.Daemon.Fail("settings_set", "bad_request", "nope");
        await host.Ui.Run(() => host.Settings.AllowLan = false);
        await host.WaitFor(() => host.Settings.HasError, "error shown");
        await host.WaitFor(() => host.Settings.AllowLan, "reverted");
    }

    [Fact]
    public async Task Custom_dns_is_validated_and_saved_with_the_mode()
    {
        await using var host = await TestHost.StartAsync();
        await host.Ui.Run(() => host.Settings.UseCustomDns = true);
        Assert.False(await host.Ui.Get(() => host.Settings.UseNoverDns));
        Assert.False(await host.Ui.Get(() => host.Settings.IsDnsSaved));
        Assert.Empty(host.Daemon.RequestsFor("settings_set"));

        await host.Ui.Run(() => host.Settings.CustomDnsText = "9.9.9.9, 999.1.1.1");
        await host.Ui.Run(() => host.Settings.SaveDnsCommand.ExecuteAsync(null));
        Assert.NotNull(await host.Ui.Get(() => host.Settings.DnsError));
        Assert.Empty(host.Daemon.RequestsFor("settings_set"));

        await host.Ui.Run(() => host.Settings.CustomDnsText = "9.9.9.9; 2620:fe::fe");
        await host.Ui.Run(() => host.Settings.SaveDnsCommand.ExecuteAsync(null));
        Assert.Equal("{\"dns\":\"custom\",\"custom_dns\":[\"9.9.9.9\",\"2620:fe::fe\"]}",
            host.Daemon.RequestsFor("settings_set").Single().Params!.ToJsonString());
        Assert.True(await host.Ui.Get(() => host.Settings.IsDnsSaved));
        Assert.True(await host.Ui.Get(() => host.Settings.UseCustomDns));

        await host.Ui.Run(() => host.Settings.UseNoverDns = true);
        await host.WaitFor(() => host.Daemon.RequestsFor("settings_set").Count() == 2, "nover dns saved");
        Assert.Equal("{\"dns\":\"nover\"}", host.Daemon.RequestsFor("settings_set").Last().Params!.ToJsonString());
    }

    [Fact]
    public async Task Api_address_is_only_editable_in_development()
    {
        await using (var production = await TestHost.StartAsync())
        {
            Assert.False(await production.Ui.Get(() => production.Settings.IsDevelopment));
            await production.Ui.Run(() => production.Settings.ApiBaseText = "https://other.example.net/v1");
            await production.Ui.Run(() => production.Settings.SaveApiBaseCommand.ExecuteAsync(null));
            Assert.Empty(production.Daemon.RequestsFor("settings_set"));
        }

        await using var dev = await TestHost.StartAsync(new FakeDaemon { Environment = "development" });
        await dev.Ui.Run(() => dev.Settings.ApiBaseText = "http://192.168.1.10:8080/v1");
        await dev.Ui.Run(() => dev.Settings.SaveApiBaseCommand.ExecuteAsync(null));
        Assert.NotNull(await dev.Ui.Get(() => dev.Settings.ApiBaseError));
        Assert.Empty(dev.Daemon.RequestsFor("settings_set"));

        await dev.Ui.Run(() => dev.Settings.ApiBaseText = "http://10.0.0.5:8080/v1");
        await dev.Ui.Run(() => dev.Settings.SaveApiBaseCommand.ExecuteAsync(null));
        Assert.Equal("{\"api_base\":\"http://10.0.0.5:8080/v1\"}", dev.Daemon.RequestsFor("settings_set").Single().Params!.ToJsonString());
    }

    [Fact]
    public async Task App_settings_are_stored_by_the_app()
    {
        await using var host = await TestHost.StartAsync();
        await host.Ui.Run(() => host.Settings.Notifications = false);
        await host.Ui.Run(() => host.Settings.StartMinimized = false);
        await host.Ui.Run(() => host.Settings.StartWithWindows = true);

        Assert.False(host.AppSettings.Stored.Notifications);
        Assert.False(host.AppSettings.Stored.StartMinimized);
        Assert.True(host.Startup.IsEnabled);
        Assert.Empty(host.Daemon.RequestsFor("settings_set"));
    }

    [Fact]
    public async Task Language_change_is_saved_and_asks_for_a_restart()
    {
        await using var host = await TestHost.StartAsync();
        await host.Ui.Run(() => host.Settings.SelectedLanguage = host.Settings.LanguageOptions.First(o => o.Code == LanguageCodes.Danish));
        Assert.Equal(LanguageCodes.Danish, host.AppSettings.Stored.Language);
        Assert.True(await host.Ui.Get(() => host.Settings.IsRestartRequired));

        await host.Ui.Run(() => host.Settings.RestartCommand.Execute(null));
        Assert.Equal(1, host.Lifecycle.Restarts);

        await host.Ui.Run(() => host.Settings.SelectedLanguage = host.Settings.LanguageOptions.First(o => o.Code == LanguageCodes.English));
        Assert.False(await host.Ui.Get(() => host.Settings.IsRestartRequired));
    }

    [Fact]
    public async Task Startup_registration_failure_is_reported_and_reverted()
    {
        await using var host = await TestHost.StartAsync();
        host.Startup.Throw = true;
        await host.Ui.Run(() => host.Settings.StartWithWindows = true);
        Assert.False(await host.Ui.Get(() => host.Settings.StartWithWindows));
        Assert.Equal("Start with Windows could not be changed.", await host.Ui.Get(() => host.Settings.ErrorMessage));
    }
}
