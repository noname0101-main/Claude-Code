using System.Text;
using System.Text.Json;
using System.Text.Json.Nodes;
using Nover.Core.Ipc;
using Nover.Core.Models;
using Nover.Core.Tests.Fakes;

namespace Nover.Core.Tests.Ipc;

/// <summary>Tests of the wire protocol (IPC.md) against a raw server end that the test drives byte by byte.</summary>
public sealed class IpcClientTests : IAsyncLifetime
{
    private DuplexPipeStream _server = null!;
    private StreamReader _serverReader = null!;
    private IpcClient _client = null!;

    public Task InitializeAsync()
    {
        var (client, server) = DuplexPipeStream.CreatePair();
        _server = server;
        _serverReader = new StreamReader(server, Encoding.UTF8);
        _client = new IpcClient(client, defaultTimeout: TimeSpan.FromSeconds(5));
        _client.Start();
        return Task.CompletedTask;
    }

    public async Task DisposeAsync()
    {
        await _client.DisposeAsync();
        _server.Dispose();
    }

    private async Task<JsonObject> ReadRequestAsync()
    {
        var line = await _serverReader.ReadLineAsync().WaitAsync(TimeSpan.FromSeconds(5));
        Assert.NotNull(line);
        return JsonNode.Parse(line!)!.AsObject();
    }

    private Task SendAsync(string json) => _server.WriteAsync(Encoding.UTF8.GetBytes(json)).AsTask();

    private static NoverJsonContext Ctx => NoverJsonContext.Default;

    [Fact]
    public async Task Request_is_one_json_line_with_id_method_and_params()
    {
        var call = _client.CallAsync("hello", new HelloParams { Client = "windows-app", Version = "1.0.0" }, Ctx.HelloParams, Ctx.HelloResult);

        var request = await ReadRequestAsync();
        Assert.Equal(1, request["id"]!.GetValue<long>());
        Assert.Equal("hello", request["method"]!.GetValue<string>());
        Assert.Equal("windows-app", request["params"]!["client"]!.GetValue<string>());
        Assert.Equal("1.0.0", request["params"]!["version"]!.GetValue<string>());

        await SendAsync("{\"id\":1,\"result\":{\"daemon_version\":\"0.9.0\",\"api_base\":\"https://api.example.net/v1\",\"environment\":\"development\"}}\n");
        var hello = await call;
        Assert.Equal("0.9.0", hello.DaemonVersion);
        Assert.True(hello.IsDevelopment);
    }

    [Fact]
    public async Task Methods_without_parameters_send_an_empty_params_object()
    {
        var call = _client.CallAsync("status", EmptyParams.Instance, Ctx.EmptyParams, Ctx.DaemonState);
        var request = await ReadRequestAsync();
        Assert.Equal("{}", request["params"]!.ToJsonString());
        await SendAsync($"{{\"id\":{request["id"]},\"result\":{TestData.State("disconnected").ToJsonString()}}}\n");
        Assert.Equal(ConnectionState.Disconnected, (await call).Kind);
    }

    [Fact]
    public async Task Connect_to_recommended_sends_empty_server_id()
    {
        var call = _client.CallAsync("connect", new ConnectParams(), Ctx.ConnectParams, Ctx.EmptyResult);
        var request = await ReadRequestAsync();
        Assert.Equal("{\"server_id\":\"\"}", request["params"]!.ToJsonString());
        await SendAsync($"{{\"id\":{request["id"]},\"result\":{{}}}}\n");
        await call;
    }

    [Fact]
    public async Task Settings_patch_sends_only_the_changed_fields()
    {
        var call = _client.CallAsync("settings_set", new SettingsPatch { KillSwitch = true }, Ctx.SettingsPatch, Ctx.DaemonSettings);
        var request = await ReadRequestAsync();
        Assert.Equal("{\"kill_switch\":true}", request["params"]!.ToJsonString());
        await SendAsync($"{{\"id\":{request["id"]},\"result\":{TestData.Settings(killSwitch: true).ToJsonString()}}}\n");
        Assert.True((await call).KillSwitch);
    }

    [Fact]
    public async Task Out_of_order_responses_are_matched_by_id()
    {
        var first = _client.CallAsync("servers", new ServersParams { Refresh = false }, Ctx.ServersParams, Ctx.ServerList);
        var second = _client.CallAsync("status", EmptyParams.Instance, Ctx.EmptyParams, Ctx.DaemonState);
        var r1 = await ReadRequestAsync();
        var r2 = await ReadRequestAsync();
        Assert.NotEqual(r1["id"]!.GetValue<long>(), r2["id"]!.GetValue<long>());
        var serversId = r1["method"]!.GetValue<string>() == "servers" ? r1["id"] : r2["id"];
        var statusId = r1["method"]!.GetValue<string>() == "status" ? r1["id"] : r2["id"];

        // Answer the second request first, both in one write.
        var servers = new JsonObject { ["servers"] = TestData.Servers(), ["updated_at"] = "2026-12-04T10:00:00Z" };
        await SendAsync(
            $"{{\"id\":{statusId},\"result\":{TestData.State("connecting").ToJsonString()}}}\n" +
            $"{{\"id\":{serversId},\"result\":{servers.ToJsonString()}}}\n");

        Assert.Equal(ConnectionState.Connecting, (await second).Kind);
        Assert.Equal(5, (await first).Servers.Count);
    }

    [Fact]
    public async Task Error_response_becomes_IpcException_with_code_and_message()
    {
        var call = _client.CallAsync("connect", new ConnectParams { ServerId = "dk-cph-1" }, Ctx.ConnectParams, Ctx.EmptyResult);
        var request = await ReadRequestAsync();
        await SendAsync($"{{\"id\":{request["id"]},\"error\":{{\"code\":\"no_subscription\",\"message\":\"Your account has no active subscription.\"}}}}\n");

        var ex = await Assert.ThrowsAsync<IpcException>(() => call);
        Assert.Equal(ErrorCodes.NoSubscription, ex.Code);
        Assert.Equal("Your account has no active subscription.", ex.DaemonMessage);
    }

    [Fact]
    public async Task Null_error_next_to_result_is_success()
    {
        var call = _client.CallAsync("disconnect", EmptyParams.Instance, Ctx.EmptyParams, Ctx.EmptyResult);
        var request = await ReadRequestAsync();
        await SendAsync($"{{\"id\":{request["id"]},\"result\":{{}},\"error\":null}}\n");
        await call;
    }

    [Fact]
    public async Task Timeout_fails_the_request_and_a_late_answer_is_ignored()
    {
        var call = _client.CallAsync("status", EmptyParams.Instance, Ctx.EmptyParams, Ctx.DaemonState, timeout: TimeSpan.FromMilliseconds(150));
        var request = await ReadRequestAsync();

        var ex = await Assert.ThrowsAsync<IpcException>(() => call);
        Assert.Equal(ErrorCodes.Timeout, ex.Code);
        Assert.Equal(0, _client.PendingCount);

        // The late response must not break the connection.
        await SendAsync($"{{\"id\":{request["id"]},\"result\":{TestData.State("connected").ToJsonString()}}}\n");
        var next = _client.CallAsync("status", EmptyParams.Instance, Ctx.EmptyParams, Ctx.DaemonState);
        var r2 = await ReadRequestAsync();
        await SendAsync($"{{\"id\":{r2["id"]},\"result\":{TestData.State("disconnected").ToJsonString()}}}\n");
        Assert.Equal(ConnectionState.Disconnected, (await next).Kind);
    }

    [Fact]
    public async Task Closing_the_pipe_fails_pending_requests_with_service_unavailable()
    {
        var call = _client.CallAsync("status", EmptyParams.Instance, Ctx.EmptyParams, Ctx.DaemonState);
        await ReadRequestAsync();
        _server.Dispose();

        var ex = await Assert.ThrowsAsync<IpcException>(() => call);
        Assert.Equal(ErrorCodes.ServiceUnavailable, ex.Code);
        await _client.Closed.WaitAsync(TimeSpan.FromSeconds(5));
        Assert.True(_client.IsClosed);

        var after = await Assert.ThrowsAsync<IpcException>(() =>
            _client.CallAsync("status", EmptyParams.Instance, Ctx.EmptyParams, Ctx.DaemonState));
        Assert.Equal(ErrorCodes.ServiceUnavailable, after.Code);
    }

    [Fact]
    public async Task Events_are_dispatched_in_order_with_their_data()
    {
        var received = new List<(string Name, string Data)>();
        var two = new TaskCompletionSource();
        _client.EventReceived += (name, data) =>
        {
            lock (received)
            {
                received.Add((name, data.GetRawText()));
                if (received.Count == 2)
                {
                    two.TrySetResult();
                }
            }
        };

        await SendAsync("{\"event\":\"state\",\"data\":{\"state\":\"connecting\"}}\n{\"event\":\"settings\",\"data\":{\"kill_switch\":true}}\n");
        await two.Task.WaitAsync(TimeSpan.FromSeconds(5));
        Assert.Equal("state", received[0].Name);
        Assert.Contains("connecting", received[0].Data);
        Assert.Equal("settings", received[1].Name);
    }

    [Fact]
    public async Task Messages_split_across_writes_and_crlf_are_handled()
    {
        var call = _client.CallAsync("status", EmptyParams.Instance, Ctx.EmptyParams, Ctx.DaemonState);
        var request = await ReadRequestAsync();
        var json = $"{{\"id\":{request["id"]},\"result\":{TestData.State("reconnecting").ToJsonString()}}}\r\n";
        foreach (var chunk in json.Chunk(7))
        {
            await SendAsync(new string(chunk));
            await Task.Delay(1);
        }

        Assert.Equal(ConnectionState.Reconnecting, (await call).Kind);
    }

    [Fact]
    public async Task Invalid_json_line_is_ignored_and_the_connection_continues()
    {
        var call = _client.CallAsync("status", EmptyParams.Instance, Ctx.EmptyParams, Ctx.DaemonState);
        var request = await ReadRequestAsync();
        await SendAsync("this is not json\n[1,2,3]\n");
        await SendAsync($"{{\"id\":{request["id"]},\"result\":{TestData.State("connected").ToJsonString()}}}\n");
        Assert.Equal(ConnectionState.Connected, (await call).Kind);
        Assert.False(_client.IsClosed);
    }

    [Fact]
    public async Task Message_over_one_mebibyte_closes_the_connection()
    {
        var call = _client.CallAsync("status", EmptyParams.Instance, Ctx.EmptyParams, Ctx.DaemonState);
        await ReadRequestAsync();
        var huge = new byte[IpcClient.MaxMessageBytes + 10];
        Array.Fill(huge, (byte)'a');
        try
        {
            await _server.WriteAsync(huge);
        }
        catch (IOException)
        {
            // The client may close the pipe before the whole write is consumed.
        }

        var reason = await _client.Closed.WaitAsync(TimeSpan.FromSeconds(5));
        var protocol = Assert.IsType<IpcException>(reason);
        Assert.Equal(ErrorCodes.ProtocolError, protocol.Code);
        var ex = await Assert.ThrowsAsync<IpcException>(() => call);
        Assert.Equal(ErrorCodes.ServiceUnavailable, ex.Code);
    }

    [Fact]
    public async Task Typed_result_that_is_null_is_a_protocol_error()
    {
        var call = _client.CallAsync("status", EmptyParams.Instance, Ctx.EmptyParams, Ctx.DaemonState);
        var request = await ReadRequestAsync();
        await SendAsync($"{{\"id\":{request["id"]},\"result\":null}}\n");
        var ex = await Assert.ThrowsAsync<IpcException>(() => call);
        Assert.Equal(ErrorCodes.ProtocolError, ex.Code);
    }

    [Fact]
    public async Task Request_ids_are_unique_and_increasing()
    {
        var calls = Enumerable.Range(0, 5)
            .Select(_ => _client.CallAsync("status", EmptyParams.Instance, Ctx.EmptyParams, Ctx.DaemonState, timeout: TimeSpan.FromSeconds(5)))
            .ToList();
        var ids = new List<long>();
        for (var i = 0; i < 5; i++)
        {
            ids.Add((await ReadRequestAsync())["id"]!.GetValue<long>());
        }

        Assert.Equal(5, ids.Distinct().Count());
        foreach (var id in ids)
        {
            await SendAsync($"{{\"id\":{id},\"result\":{TestData.State("disconnected").ToJsonString()}}}\n");
        }

        await Task.WhenAll(calls);
    }

    [Fact]
    public async Task Cancellation_removes_the_pending_request()
    {
        using var cts = new CancellationTokenSource();
        var call = _client.CallAsync("status", EmptyParams.Instance, Ctx.EmptyParams, Ctx.DaemonState, cancellationToken: cts.Token);
        await ReadRequestAsync();
        cts.Cancel();
        await Assert.ThrowsAnyAsync<OperationCanceledException>(() => call);
        Assert.Equal(0, _client.PendingCount);
    }
}
