using System.Diagnostics;
using System.Globalization;
using System.Text;
using System.Text.RegularExpressions;

namespace Track.Core;

/// <summary>Only local Android SDK emulators. Never selects a default device.</summary>
public static partial class Emulator
{
    [GeneratedRegex(@"^emulator-(\d{4,5})$", RegexOptions.CultureInvariant)]
    private static partial Regex EmulatorId();

    private static bool IsEmulator(string id)
    {
        var m = EmulatorId().Match(id);
        return m.Success && int.Parse(m.Groups[1].Value, CultureInfo.InvariantCulture) is >= 1024 and < 65535;
    }

    public static string? FindAdb()
    {
        var local = Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData);
        foreach (var root in new[]{Environment.GetEnvironmentVariable("ANDROID_HOME"),
            Environment.GetEnvironmentVariable("ANDROID_SDK_ROOT"), Path.Combine(local,"Android","Sdk"),
            @"E:\Android\SDK"})
        {
            if (string.IsNullOrWhiteSpace(root) || !Path.IsPathFullyQualified(root)) continue;
            string path = Path.Combine(root, "platform-tools", "adb.exe");
            if (File.Exists(path)) return path;
        }
        foreach (string item in (Environment.GetEnvironmentVariable("PATH") ?? "").Split(Path.PathSeparator))
        {
            var folder = item.Trim().Trim('"');
            if (Path.IsPathFullyQualified(folder) && File.Exists(Path.Combine(folder,"adb.exe")))
                return Path.Combine(folder,"adb.exe");
        }
        return null;
    }

    private static async Task<string> Adb(CancellationToken stop, params string[] args)
    {
        var exe = FindAdb() ?? throw new FileNotFoundException("找不到 Android SDK 的 adb.exe。请检查 ANDROID_HOME 或 PATH。");
        var start = new ProcessStartInfo(exe)
        {
            UseShellExecute = false, CreateNoWindow = true, RedirectStandardOutput = true,
            RedirectStandardError = true, StandardOutputEncoding = Encoding.UTF8,
            StandardErrorEncoding = Encoding.UTF8
        };
        start.Environment.Remove("ADB_SERVER_SOCKET");
        start.Environment.Remove("ANDROID_ADB_SERVER_ADDRESS");
        foreach (var arg in args) start.ArgumentList.Add(arg);
        using var cts = CancellationTokenSource.CreateLinkedTokenSource(stop);
        cts.CancelAfter(TimeSpan.FromSeconds(6));
        using var process = Process.Start(start) ?? throw new IOException("无法启动 ADB。");
        try
        {
            var output = process.StandardOutput.ReadToEndAsync(cts.Token);
            var error = process.StandardError.ReadToEndAsync(cts.Token);
            await process.WaitForExitAsync(cts.Token);
            var response = (await output).Trim();
            var err = (await error).Trim();
            if (process.ExitCode != 0 || response.StartsWith("KO",StringComparison.Ordinal) ||
                err.Contains("error:",StringComparison.OrdinalIgnoreCase))
                throw new IOException("模拟器未响应或拒绝位置更新。请检查所选虚拟设备。");
            return response;
        }
        catch (OperationCanceledException)
        {
            try { if (!process.HasExited) process.Kill(); } catch (InvalidOperationException) { }
            stop.ThrowIfCancellationRequested();
            throw new IOException("连接模拟器超时。请检查设备后重新连接。");
        }
    }

    public static async Task<VirtualDevice[]> Devices(CancellationToken ct = default)
    {
        if (FindAdb() == null) return [];
        var output = await Adb(ct, "devices");
        var devices = new List<VirtualDevice>();
        foreach (var line in output.Split('\n'))
        {
            var fields = line.Split((char[]?)null, StringSplitOptions.RemoveEmptyEntries);
            if (fields.Length >= 2 && fields[1] == "device" && IsEmulator(fields[0]))
                devices.Add(new(fields[0], "Android 模拟器 · " + fields[0]));
        }
        return devices.ToArray();
    }

    public static async Task<string> Verify(string id, CancellationToken ct)
    {
        if (string.IsNullOrEmpty(id) || !IsEmulator(id) ||
            !(await Devices(ct)).Any(d=>d.Id==id))
            throw new InvalidOperationException("请选择一台已启动的本机 Android 模拟器。");
        var result = await Adb(ct,"-s",id,"emu","avd","name");
        var name = result.Split(['\r','\n'],StringSplitOptions.RemoveEmptyEntries).FirstOrDefault();
        if (string.IsNullOrWhiteSpace(name) || name == "OK")
            throw new InvalidOperationException("无法识别所选虚拟设备。");
        return name;
    }

    internal static async Task Send(string id, Sample position, CancellationToken ct)
    {
        if (!IsEmulator(id)) throw new ArgumentException("只允许发送到本机模拟器。");
        string F(double value) => value.ToString("0.000000000",CultureInfo.InvariantCulture);
        var knots = position.Pace > 0 ? 1000.0 / position.Pace * 3600 / 1852 : 0;
        var result = await Adb(ct, "-s",id,"emu","geo","fix", F(position.Position.Lon),
            F(position.Position.Lat),"0","6",F(knots));
        if (!result.EndsWith("OK", StringComparison.Ordinal))
            throw new IOException("位置未获模拟器确认，回放已暂停。");
    }
}
