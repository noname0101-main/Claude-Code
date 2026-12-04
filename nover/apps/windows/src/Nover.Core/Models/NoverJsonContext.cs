using System.Text.Json.Serialization;

namespace Nover.Core.Models;

/// <summary>Source-generated System.Text.Json metadata for every IPC object (no reflection at runtime).</summary>
[JsonSourceGenerationOptions(
    DefaultIgnoreCondition = JsonIgnoreCondition.WhenWritingNull,
    WriteIndented = false,
    AllowTrailingCommas = false,
    ReadCommentHandling = System.Text.Json.JsonCommentHandling.Disallow)]
[JsonSerializable(typeof(DaemonState))]
[JsonSerializable(typeof(ServerView))]
[JsonSerializable(typeof(ServerList))]
[JsonSerializable(typeof(List<ServerView>))]
[JsonSerializable(typeof(Account))]
[JsonSerializable(typeof(Device))]
[JsonSerializable(typeof(DeviceList))]
[JsonSerializable(typeof(DaemonSettings))]
[JsonSerializable(typeof(SettingsPatch))]
[JsonSerializable(typeof(HelloResult))]
[JsonSerializable(typeof(HelloParams))]
[JsonSerializable(typeof(EmptyParams))]
[JsonSerializable(typeof(EmptyResult))]
[JsonSerializable(typeof(CredentialsParams))]
[JsonSerializable(typeof(EmailParams))]
[JsonSerializable(typeof(PasswordResetConfirmParams))]
[JsonSerializable(typeof(ServersParams))]
[JsonSerializable(typeof(FavoriteParams))]
[JsonSerializable(typeof(ConnectParams))]
[JsonSerializable(typeof(IdParams))]
[JsonSerializable(typeof(ErrorInfo))]
public sealed partial class NoverJsonContext : JsonSerializerContext
{
}
