using Nover.Core.Tests.Fakes;
using Nover.Core.ViewModels;

namespace Nover.Core.Tests.ViewModels;

/// <summary>Settings → Split tunnelling, and its line on the dashboard.</summary>
public sealed class SplitTunnelTests
{
    [Fact]
    public async Task Shows_the_programs_and_folders_noverd_has()
    {
        var daemon = new FakeDaemon { Settings = TestData.Settings(false, "nover", null, @"C:\Games", @"D:\Tools\fetch.exe") };
        await using var host = await TestHost.StartAsync(daemon);
        await host.WaitFor(() => host.Settings.SplitApps.Count == 2, "two entries");
        var items = await host.Ui.Get(() => host.Settings.SplitApps.ToList());
        Assert.Equal("Games", items[0].Name);
        Assert.True(items[0].IsFolder);
        Assert.Equal("Folder: every program inside", items[0].KindText);
        Assert.Equal("fetch.exe", items[1].Name);
        Assert.False(items[1].IsFolder);
        Assert.Equal("Program", items[1].KindText);
        Assert.True(await host.Ui.Get(() => host.Settings.HasSplitApps));
        Assert.True(await host.Ui.Get(() => host.Settings.CanAddSplitApp));
    }

    [Fact]
    public async Task Adding_a_program_sends_the_whole_list()
    {
        var daemon = new FakeDaemon { Settings = TestData.Settings(false, "nover", null, @"C:\Games") };
        await using var host = await TestHost.StartAsync(daemon);
        host.Picker.Program = @"D:\Tools\fetch.exe";
        await host.Ui.Run(() => host.Settings.AddSplitProgramCommand.ExecuteAsync(null));
        var sent = await host.Daemon.WaitForRequestAsync("settings_set");
        Assert.Equal("{\"split_apps\":[\"C:\\\\Games\",\"D:\\\\Tools\\\\fetch.exe\"]}", sent.Params!.ToJsonString());
        await host.WaitFor(() => host.Settings.SplitApps.Count == 2, "added");
    }

    [Fact]
    public async Task Adding_a_folder_uses_the_folder_dialog()
    {
        await using var host = await TestHost.StartAsync();
        host.Picker.Folder = @"C:\Program Files (x86)\Steam";
        await host.Ui.Run(() => host.Settings.AddSplitFolderCommand.ExecuteAsync(null));
        var sent = await host.Daemon.WaitForRequestAsync("settings_set");
        Assert.Equal("{\"split_apps\":[\"C:\\\\Program Files (x86)\\\\Steam\"]}", sent.Params!.ToJsonString());
        await host.WaitFor(() => host.Settings.SplitApps.Count == 1 && host.Settings.SplitApps[0].IsFolder, "folder added");
    }

    [Fact]
    public async Task Cancelling_or_choosing_a_listed_path_sends_nothing()
    {
        var daemon = new FakeDaemon { Settings = TestData.Settings(false, "nover", null, @"C:\Games\game.exe") };
        await using var host = await TestHost.StartAsync(daemon);
        host.Picker.Program = null;
        await host.Ui.Run(() => host.Settings.AddSplitProgramCommand.ExecuteAsync(null));
        host.Picker.Program = @"c:\games\GAME.EXE";
        await host.Ui.Run(() => host.Settings.AddSplitProgramCommand.ExecuteAsync(null));
        await host.Ui.Drain();
        Assert.Equal(2, host.Picker.Calls);
        Assert.Empty(host.Daemon.RequestsFor("settings_set"));
    }

    [Fact]
    public async Task Removing_sends_the_list_without_it()
    {
        var daemon = new FakeDaemon { Settings = TestData.Settings(false, "nover", null, @"C:\Games", @"D:\Tools\fetch.exe") };
        await using var host = await TestHost.StartAsync(daemon);
        await host.WaitFor(() => host.Settings.SplitApps.Count == 2, "two entries");
        await host.Ui.Run(() => host.Settings.SplitApps[0].RemoveCommand.ExecuteAsync(null));
        var sent = await host.Daemon.WaitForRequestAsync("settings_set");
        Assert.Equal("{\"split_apps\":[\"D:\\\\Tools\\\\fetch.exe\"]}", sent.Params!.ToJsonString());
        await host.WaitFor(() => host.Settings.SplitApps.Count == 1, "removed");
    }

    [Fact]
    public async Task A_refused_path_shows_why_and_keeps_the_list()
    {
        await using var host = await TestHost.StartAsync();
        host.Daemon.Fail("settings_set", "split_protected", @"C:\Windows cannot bypass the VPN");
        host.Picker.Folder = @"C:\Windows";
        await host.Ui.Run(() => host.Settings.AddSplitFolderCommand.ExecuteAsync(null));
        await host.WaitFor(() => host.Settings.HasSplitError, "error shown");
        Assert.StartsWith("That cannot bypass the VPN", await host.Ui.Get(() => host.Settings.SplitError));
        Assert.Empty(await host.Ui.Get(() => host.Settings.SplitApps.ToList()));
        Assert.False(await host.Ui.Get(() => host.Settings.HasError)); // shown in the section, not at the top
    }

    [Fact]
    public async Task A_failing_file_dialog_is_reported()
    {
        await using var host = await TestHost.StartAsync();
        host.Picker.Throw = new InvalidOperationException("no window");
        await host.Ui.Run(() => host.Settings.AddSplitProgramCommand.ExecuteAsync(null));
        Assert.Equal("The file dialog could not be opened.", await host.Ui.Get(() => host.Settings.SplitError));
        Assert.Empty(host.Daemon.RequestsFor("settings_set"));
    }

    [Fact]
    public async Task Nothing_more_can_be_added_at_the_limit()
    {
        var many = Enumerable.Range(0, SettingsViewModel.MaxSplitApps).Select(i => $@"C:\Games\g{i}.exe").ToArray();
        var daemon = new FakeDaemon { Settings = TestData.Settings(false, "nover", null, many) };
        await using var host = await TestHost.StartAsync(daemon);
        await host.WaitFor(() => host.Settings.IsSplitAtLimit, "at the limit");
        Assert.False(await host.Ui.Get(() => host.Settings.CanAddSplitApp));
        Assert.Equal("You can choose at most 64 programs and folders.", await host.Ui.Get(() => host.Settings.SplitLimitText));
        host.Picker.Program = @"C:\Other\x.exe";
        await host.Ui.Run(() => host.Settings.AddSplitProgramCommand.ExecuteAsync(null));
        Assert.Equal(0, host.Picker.Calls);
    }

    [Fact]
    public async Task A_service_that_sends_null_lists_shows_none()
    {
        // A fresh noverd sent "split_apps": null, and the dashboard's count of
        // it closed the Windows app.
        var settings = TestData.Settings();
        settings["split_apps"] = null;
        settings["custom_dns"] = null;
        await using var host = await TestHost.StartAsync(new FakeDaemon { Settings = settings });
        await host.WaitFor(() => host.Dashboard.SplitText == "Off", "no programs chosen");
        Assert.False(await host.Ui.Get(() => host.Settings.HasSplitApps));
        Assert.Empty(await host.Ui.Get(() => host.Settings.SplitApps.ToList()));
    }

    [Fact]
    public async Task Dashboard_says_what_bypasses_the_vpn()
    {
        var daemon = new FakeDaemon { Settings = TestData.Settings(false, "nover", null, @"C:\Games", @"D:\Tools\fetch.exe") };
        await using var host = await TestHost.StartAsync(daemon);
        await host.WaitFor(() => host.Dashboard.SplitText == "2 chosen, used when connected", "chosen count");

        var server = TestData.Server("dk-cph-1", "DK", "Denmark", "Copenhagen");
        await host.Daemon.PushStateAsync(TestData.State("connected", isProtected: true, server: server, splitApps: 2));
        await host.WaitFor(() => host.Dashboard.SplitText == "2 programs or folders bypass the VPN", "active count");

        // Connected without split tunnelling (it was chosen after connecting).
        await host.Daemon.PushStateAsync(TestData.State("connected", isProtected: true, server: server, splitApps: 0));
        await host.WaitFor(() => host.Dashboard.SplitText == "Off", "off in this connection");
    }
}
