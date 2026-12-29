using System.Diagnostics;

namespace Track.Core;

/// <summary>Serializes playback transitions and sends. A device error freezes the
/// timeline at the last confirmed position. Resume always verifies the same AVD.</summary>
public sealed class Playback : IDisposable
{
    private readonly SemaphoreSlim mutex = new(1,1);
    private readonly CancellationTokenSource shutdown = new();
    private readonly Stopwatch clock = new();
    private Timeline? timeline;
    private string? avd;
    private double origin, nextSend, confirmed;
    private int count;
    private DateTimeOffset started;
    private volatile PlaybackProgress current = new();
    public PlaybackProgress Current => current;
    public event Action<PlaybackProgress>? Changed;

    public Playback() { _ = Ticks(); }
    private async Task Ticks()
    {
        using var timer = new PeriodicTimer(TimeSpan.FromMilliseconds(50));
        var token = shutdown.Token;
        try
        {
            while (await timer.WaitForNextTickAsync(token))
            {
                if (current.State != "running" || !await mutex.WaitAsync(0,token)) continue;
                try
                {
                    if(current.State=="running" && timeline!=null)
                    {
                        var sec = Math.Min(timeline.Info.Duration,origin+clock.Elapsed.TotalSeconds);
                        if (sec>=nextSend || sec>=timeline.Info.Duration || sec-current.Elapsed>=.175)
                            await Step(sec,token);
                    }
                }
                finally { mutex.Release(); }
            }
        }
        catch (OperationCanceledException) when(token.IsCancellationRequested) {}
    }

    private PlaybackProgress Set(PlaybackProgress state)
    {
        current = state;
        Changed?.Invoke(state);
        return state;
    }

    private async Task<PlaybackProgress> Step(double sec, CancellationToken ct)
    {
        var plan = timeline!;
        var item = plan.At(sec);
        var done = sec >= plan.Info.Duration;
        var preview = current.Device == "preview";
        if (sec>=nextSend || done)
        {
            try
            {
                if(!preview) await Emulator.Send(current.Device,item,ct);
                confirmed = sec;
                count++;
                nextSend = Math.Max(nextSend+1,Math.Floor(sec)+1);
                if(done) clock.Stop();
            }
            catch (Exception e) when(!ct.IsCancellationRequested)
            {
                clock.Reset(); origin = confirmed;
                var last = plan.At(origin);
                return Set(current with {State="disconnected",Elapsed=origin,Distance=last.Distance,
                    Position=last.Position,Pace=last.Pace,Message=e.Message});
            }
        }
        return Set(current with {
            State=done?"completed":"running", Elapsed=sec, Distance=item.Distance,
            Position=item.Position,Pace=item.Pace,
            Message=done ? (preview?"本地预览完成":"控制端回放完成，请对照设备实测结果。") :
                preview?"本地预览 · 未发送至设备":"模拟器回放中"});
    }

    public async Task<PlaybackProgress> Start(Timeline plan,string device)
    {
        var token=shutdown.Token;
        await mutex.WaitAsync(token);
        try
        {
            if(current.State is "running" or "paused" or "disconnected")
                throw new InvalidOperationException("请先停止当前回放。");
            avd = device=="preview" ? null : await Emulator.Verify(device,token);
            origin=nextSend=confirmed=0;
            count=0; timeline=plan; started=DateTimeOffset.Now;
            current = new("running",device,plan.At(0).Position,0,0,plan.Info.Duration,plan.Info.Distance,0);
            clock.Restart();
            return await Step(0,token);
        }
        finally { mutex.Release(); }
    }

    public async Task<PlaybackProgress> Command(string command)
    {
        var token=shutdown.Token;
        await mutex.WaitAsync(token);
        try
        {
            switch (command)
            {
                case "pause" when current.State=="running":
                    clock.Reset();
                    return Set(current with {State="paused",Message="回放已暂停，其他应用仍可能计时。"});
                case "stop" when current.State is "running" or "paused" or "disconnected":
                    clock.Reset();
                    return Set(current with {State="stopped",Message="已停止。不会继续发送位置。"});
                case "resume" when current.State is "paused" or "disconnected":
                    if(avd!=null && (await Emulator.Verify(current.Device,token))!=avd)
                        throw new InvalidOperationException("虚拟设备已变更，请连接原设备或结束本次回放。");
                    origin=current.Elapsed;
                    nextSend=origin;
                    clock.Restart();
                    return await Step(origin,token);
                default: return current;
            }
        }
        finally { mutex.Release(); }
    }

    public async Task<object> Report()
    {
        await mutex.WaitAsync(shutdown.Token);
        try
        {
            var c=current;
            if(timeline==null) throw new InvalidOperationException("尚未开始回放。");
            return new {
                report="TrackLab / 控制端回放摘要", version="1.0.0", started,
                captured=DateTimeOffset.Now, c.State, c.Device,
                source=c.Device=="preview"?"本地预览":"Android 模拟器控制端",
                note="仅记录控制端数据；应用内轨迹和读数需独立核对。",
                targetMetres=c.TotalDistance, targetSeconds=c.Duration,
                targetSecondsPerKm=timeline.Info.Pace,
                playedMetres=c.Distance, activeSeconds=c.Elapsed,
                playedSecondsPerKm=c.Distance>0 ? c.Elapsed*1000/c.Distance : (double?)null,
                acknowledgedFixes=c.Device=="preview"?0:count,
                warning=timeline.Info.Warning
            };
        }
        finally {mutex.Release();}
    }
    public void Dispose() => shutdown.Cancel();
}
