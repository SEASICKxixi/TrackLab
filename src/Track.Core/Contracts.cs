namespace Track.Core;

public readonly record struct GeoPoint(double Lat, double Lon);
public sealed record TrackSegment(string Name, GeoPoint[] Points, double[]? Seconds = null);
public sealed record WalkWay(long[] Ids, GeoPoint[] Points, bool IsTrack = false);
public sealed record RoadGraph(WalkWay[] Ways);
public sealed record RouteCheck(bool Valid, int[] Outside, string Message);

public sealed record PaceLeg(double Distance, double Pace);

public sealed record Settings
{
    public string Mode { get; init; } = "steady";
    public string Pair { get; init; } = "paceDistance";
    public double Pace { get; init; } = 360;
    public double Distance { get; init; } = 400;
    public double Duration { get; init; } = 144;
    public PaceLeg[] Segments { get; init; } = [new(200,390),new(200,330)];
}

public sealed record TrackProject
{
    public string Name { get; init; } = "新测试";
    public bool Demo { get; init; }
    public GeoPoint[] Area { get; init; } = [];
    public GeoPoint[] Points { get; init; } = [];
    public double[]? Seconds { get; init; }
    public GeoPoint[][] Extra { get; init; } = [];
    public Settings Settings { get; init; } = new();
    public RoadGraph? Roads { get; init; }
}

public sealed record PlanInfo(double Distance, double Pace, double Duration,
    double Length, bool Closed, GeoPoint End, double Laps, string Warning);

public sealed record PlaybackProgress(
    string State = "idle", string Device = "preview", GeoPoint? Position = null,
    double Elapsed = 0, double Distance = 0, double Duration = 0,
    double TotalDistance = 0, double Pace = 0, string Message = "");

public sealed record VirtualDevice(string Id, string Name);
