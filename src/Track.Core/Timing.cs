namespace Track.Core;

public readonly record struct Sample(GeoPoint Position, double Distance, double Pace);

/// <summary>One frozen route and a piecewise-linear distance/time curve. All units are metres and seconds.</summary>
public sealed class Timeline
{
    private readonly GeoPoint[] points;
    private readonly double[] along;
    private readonly double[] timeKeys;
    private readonly double[] distanceKeys;
    public PlanInfo Info { get; }

    public static bool IsClosed(GeoPoint[] points) => points.Length > 2 && points[0] == points[^1];

    private static double Positive(double n, string field) => n > 0 && double.IsFinite(n)
        ? n : throw new ArgumentException(field + "必须是大于零的数字。");

    private static void CheckPace(double n)
    {
        if (!double.IsFinite(n) || n < 180 - 1e-7 || n > 720 + 1e-7)
            throw new ArgumentException("配速须在 3′00″ 至 12′00″ / 公里之间，请调整目标。");
    }

    public static (double Distance, double Duration, double Pace) Targets(Settings settings)
    {
        var (d, t, p) = (settings.Distance, settings.Duration, settings.Pace);
        switch (settings.Pair)
        {
            case "paceDistance": t = d * p / 1000; break;
            case "paceTime": d = t * 1000 / p; break;
            case "distanceTime": p = t * 1000 / d; break;
            default: throw new ArgumentException("请选择距离、配速和时间中的两项。");
        }
        CheckPace(p);
        return (Positive(d, "距离"), Positive(t, "时间"), p);
    }

    public Timeline(TrackProject project)
    {
        var s = project.Settings ?? throw new ArgumentException("请填写测试参数。");
        points = project.Points?.ToArray() ?? [];
        var area = project.Area ?? [];
        if (points.Length < 2) throw new ArgumentException("请先生成、绘制或导入一条路线。");
        var boundary = Routes.Validate(area, points);
        if (!boundary.Valid) throw new ArgumentException(boundary.Message);
        along = new double[points.Length];
        for (var i = 1; i < points.Length; i++)
            along[i] = along[i-1] + Geo.Distance(points[i-1], points[i]);
        var length = Positive(along[^1], "路线长度");
        var closed = IsClosed(points);
        string warning = "";
        double d, t, p;
        if (s.Mode == "original")
        {
            if (project.Seconds is not { } secs || secs.Length != points.Length ||
                secs[0] != 0 || !double.IsFinite(secs[^1]))
                throw new ArgumentException("没有可用的原始时间，请切换到匀速或分段模式。");
            timeKeys = secs.ToArray();
            distanceKeys = along;
            for (int i = 1; i < secs.Length; i++)
            {
                if (!(secs[i] > secs[i-1]))
                    throw new ArgumentException("原始时间缺失、重复或倒序，请切换配速模式。");
                var delta = along[i] - along[i-1];
                var v = delta == 0 ? 0 : (secs[i] - secs[i-1]) * 1000 / delta;
                if (delta == 0 || v < 179.999 || v > 720.001)
                    warning = "原始轨迹含停顿或超出设定配速的路段。将按原时间回放，不计为范围内测试通过。";
            }
            (d, t) = (length, secs[^1]);
            p = t / d * 1000;
        }
        else
        {
            (d, t, p) = Targets(s);
            if (!closed && d - length > .01)
                throw new ArgumentException($"单程路线只有 {length:F1} 米。请调整目标或先手动闭合路线。");
            if (s.Mode == "steady")
            {
                timeKeys = [0, t];
                distanceKeys = [0, d];
            }
            else if (s.Mode == "segments")
            {
                if (s.Segments is not { Length: > 0 } legs)
                    throw new ArgumentException("请添加配速分段。");
                timeKeys = new double[legs.Length + 1];
                distanceKeys = new double[legs.Length + 1];
                for (int i = 0; i < legs.Length; i++)
                {
                    var leg = legs[i] ?? throw new ArgumentException("分段数据不完整。");
                    CheckPace(leg.Pace);
                    distanceKeys[i+1] = distanceKeys[i] + Positive(leg.Distance, "分段距离");
                    timeKeys[i+1] = timeKeys[i] + leg.Distance * leg.Pace / 1000;
                }
                if (Math.Abs(d - distanceKeys[^1]) > .01 || Math.Abs(t - timeKeys[^1]) > .05)
                    throw new ArgumentException($"分段共 {distanceKeys[^1]:0.##} 米、{timeKeys[^1]:0.##} 秒，目标为 {d:0.##} 米、{t:0.##} 秒，请调整。");
                d = distanceKeys[^1]; t = timeKeys[^1]; p = t * 1000 / d;
            }
            else throw new ArgumentException("请选择有效的配速模式。");
        }
        if (!double.IsFinite(p) || !double.IsFinite(t) || !double.IsFinite(d / length))
            throw new ArgumentException("运动参数超出可计算的范围。");
        Info = new(d, p, t, length, closed, PositionAt(d), d/length, warning);
    }

    // Find the first key strictly after the requested time or position. Equal positions
    // are legal in an imported track, but equal timestamps are not.
    private static int Next(double[] keys, double value)
    {
        var lo = 1;
        var hi = keys.Length - 1;
        while (lo < hi)
        {
            int mid = lo + (hi - lo) / 2;
            if (keys[mid] <= value) lo = mid + 1;
            else hi = mid;
        }
        return lo;
    }

    private GeoPoint PositionAt(double d)
    {
        double length = along[^1];
        if (IsClosed(points)) d %= length;
        if (d >= length) return points[^1];
        if (d <= 0) return points[0];
        int k = Next(along, d);
        var a = points[k-1]; var b = points[k];
        var ratio = (d - along[k-1]) / (along[k] - along[k-1]);
        return new(a.Lat + ratio * (b.Lat-a.Lat), a.Lon + ratio * (b.Lon-a.Lon));
    }

    public Sample At(double elapsed)
    {
        elapsed = Math.Clamp(elapsed, 0, Info.Duration);
        int k = Next(timeKeys, elapsed);
        var dt = timeKeys[k] - timeKeys[k-1];
        var ds = distanceKeys[k] - distanceKeys[k-1];
        double distance = elapsed >= Info.Duration ? Info.Distance :
            distanceKeys[k-1] + (elapsed - timeKeys[k-1]) / dt * ds;
        return new(PositionAt(distance), distance, ds <= 0 ? 0 : dt * 1000 / ds);
    }
}

public static class Example
{
    // Fully synthetic test geometry at the equator, unrelated to any real institution.
    public static TrackProject Stadium()
    {
        const double metresPerDegree = 111195.0802335329;
        const int arcs = 64;
        const double straight = 84;
        double radius = (400 - 2*straight) / (4*arcs*Math.Sin(Math.PI/(2*arcs)));
        GeoPoint Pt(double x, double y) => new(y/metresPerDegree, x/metresPerDegree);
        var path = new List<GeoPoint>{Pt(0,radius)};
        for (int side = 1; side >= -1; side -= 2)
        {
            for (int i=0; i<=arcs; i++)
            {
                double angle = i*Math.PI/arcs;
                path.Add(Pt(side*(straight/2+radius*Math.Sin(angle)),side*radius*Math.Cos(angle)));
            }
            path.Add(Pt(0,-side*radius));
        }
        var points = path.ToArray();
        var ids = Enumerable.Range(1,points.Length).Select(i => (long)i).ToArray();
        ids[^1]=ids[0];
        return new TrackProject {
            Demo = true, Name = "400 米测试环线",
            Points = points,
            Area = [Pt(-95,36), Pt(-75,52), Pt(74,52), Pt(96,32), Pt(96,-32), Pt(72,-52),Pt(-75,-52),Pt(-95,-32)],
            Roads = new([new(ids,points,true)])
        };
    }
}
