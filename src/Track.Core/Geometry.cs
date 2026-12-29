using NetTopologySuite.Geometries;
using NetTopologySuite.Geometries.Prepared;

namespace Track.Core;

public static class Geo
{
    private const double Radians = Math.PI / 180;
    private const double EarthRadius = 6371008.8;

    internal static bool IsValid(GeoPoint p) =>
        p.Lat is >= -90 and <= 90 && p.Lon is >= -180 and <= 180;

    public static double Distance(GeoPoint a, GeoPoint b)
    {
        if (!IsValid(a) || !IsValid(b))
            throw new ArgumentException("请检查经纬度范围。");
        var dy = Math.Sin((b.Lat - a.Lat) * Radians / 2);
        var dx = Math.Sin((b.Lon - a.Lon) * Radians / 2);
        var h = dy * dy + Math.Cos(a.Lat * Radians) * Math.Cos(b.Lat * Radians) * dx * dx;
        return 2 * EarthRadius * Math.Asin(Math.Sqrt(Math.Clamp(h, 0, 1)));
    }

    public static double Length(GeoPoint[] points)
    {
        double length = 0;
        for (int i = 1; i < points.Length; i++)
            length += Distance(points[i - 1], points[i]);
        return length;
    }

    // Project onto a short road segment with longitude scaled to the local latitude.
    internal static GeoPoint Nearest(GeoPoint p, GeoPoint a, GeoPoint b)
    {
        var scale = Math.Cos(p.Lat * Radians);
        var dx = (b.Lon - a.Lon) * scale;
        var dy = b.Lat - a.Lat;
        var norm = dx * dx + dy * dy;
        if (norm == 0) return a;
        var t = ((p.Lon - a.Lon) * scale * dx + (p.Lat - a.Lat) * dy) / norm;
        if (t <= 0) return a;
        if (t >= 1) return b;
        return new GeoPoint(a.Lat + dy * t, a.Lon + (b.Lon - a.Lon) * t);
    }
}

/// <summary>
/// Topology uses the same straight lon/lat segments as playback. All lengths
/// are evaluated separately on the sphere. A point exactly on the edge is allowed.
/// </summary>
internal sealed class Boundary
{
    private static readonly GeometryFactory Factory = new();
    private readonly IPreparedGeometry _shape;
    private readonly Envelope _bounds;

    internal Boundary(GeoPoint[] area)
    {
        if (area.Length < 3)
            throw new ArgumentException("请先在地图上圈定区域，至少需要三个不同的点。");
        var ring = new List<Coordinate>(area.Length + 1);
        foreach (var p in area)
        {
            if (!Geo.IsValid(p)) throw new ArgumentException("区域包含无效坐标。");
            if (ring.Count == 0 || ring[^1].X != p.Lon || ring[^1].Y != p.Lat)
                ring.Add(ToXY(p));
        }
        if (!ring[^1].Equals2D(ring[0])) ring.Add(ring[0].Copy());
        if (ring.Count < 4)
            throw new ArgumentException("请至少选择三个不同的区域顶点。");
        var polygon = Factory.CreatePolygon(ring.ToArray());
        if (!polygon.IsValid || polygon.Area <= 0)
            throw new ArgumentException("区域边界交叉或没有面积，请重新圈选。");
        _bounds = polygon.EnvelopeInternal;
        if (_bounds.Width >= 180)
            throw new ArgumentException("不支持跨越国际日期变更线的区域，请缩小范围。");
        _shape = PreparedGeometryFactory.Prepare(polygon);
    }

    private static Coordinate ToXY(GeoPoint p) => new(p.Lon, p.Lat);

    internal bool Contains(GeoPoint p) =>
        Geo.IsValid(p) && _bounds.Contains(p.Lon, p.Lat) && _shape.Covers(Factory.CreatePoint(ToXY(p)));

    internal bool Contains(GeoPoint a, GeoPoint b)
    {
        if (a == b) return Contains(a); // Timed tracks may include a pause.
        if (!Geo.IsValid(a) || !Geo.IsValid(b) ||
            !_bounds.Contains(a.Lon, a.Lat) || !_bounds.Contains(b.Lon, b.Lat)) return false;
        return _shape.Covers(Factory.CreateLineString(new[] { ToXY(a), ToXY(b) }));
    }
}
