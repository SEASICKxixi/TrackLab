using System.Globalization;
using System.Xml;
using System.Xml.Linq;

namespace Track.Core;

/// <summary>Local files only. Never follow a DTD, a KML link or an external entity.</summary>
public static class Imports
{
    public static TrackSegment[] ReadTracks(string path) =>
        ReadXml(path, 16, ReadSegments);

    public static RoadGraph ReadOsm(string path) =>
        ReadXml(path, 64, ReadWays);

    private static T ReadXml<T>(string path, int maxMiB, Func<XmlReader, T> parse)
    {
        try
        {
            using var file = File.OpenRead(path);
            if (file.Length > maxMiB * 1024L * 1024)
                throw new InvalidDataException($"文件超过 {maxMiB} MiB，请导出更小的区域或轨迹。");
            using var reader = XmlReader.Create(file, new XmlReaderSettings
            {
                DtdProcessing = DtdProcessing.Prohibit,
                XmlResolver = null,
                MaxCharactersInDocument = maxMiB * 1024L * 1024,
                IgnoreComments = true,
                IgnoreProcessingInstructions = true,
                IgnoreWhitespace = true
            });
            reader.MoveToContent();
            return parse(reader);
        }
        catch (XmlException ex)
        {
            throw new InvalidDataException($"第 {ex.LineNumber} 行 XML 无效。请检查格式并移除 DTD 或外部实体。", ex);
        }
        catch (Exception ex) when (ex is IOException or UnauthorizedAccessException)
        {
            throw new IOException("无法读取本地文件，请检查路径和访问权限。", ex);
        }
    }

    private static GeoPoint Point(string? lat, string? lon)
    {
        if (!double.TryParse(lat, NumberStyles.Float, CultureInfo.InvariantCulture, out var y) ||
            !double.TryParse(lon, NumberStyles.Float, CultureInfo.InvariantCulture, out var x) ||
            !Geo.IsValid(new GeoPoint(y, x)))
            throw new InvalidDataException("文件中的经纬度缺失或超出范围，请检查原始坐标。");
        return new GeoPoint(y, x);
    }

    private static double[]? Times(List<string?> values, int pointCount)
    {
        if (values.Count != pointCount) return null;
        var seconds = new double[pointCount];
        DateTimeOffset origin = default;
        for (int i = 0; i < values.Count; i++)
        {
            var value = values[i];
            if (value is null || !value.Contains('T') ||
                !DateTimeOffset.TryParse(value, CultureInfo.InvariantCulture,
                    DateTimeStyles.AssumeUniversal | DateTimeStyles.AdjustToUniversal, out var t))
                return null;
            if (i == 0) origin = t;
            seconds[i] = (t - origin).TotalSeconds;
            if (i > 0 && seconds[i] <= seconds[i - 1]) return null;
        }
        return seconds;
    }

    private static TrackSegment[] ReadSegments(XmlReader reader)
    {
        bool gpx = reader.LocalName == "gpx";
        if (!gpx && reader.LocalName != "kml")
            throw new InvalidDataException("请选择 GPX 或 KML 格式的轨迹。");

        var segments = new List<TrackSegment>();
        int total = 0;
        // Each trkseg, route, LineString and gx:Track is an independent choice.
        // Never connect unrelated pieces, even when their timestamps are adjacent.
        string? name = null;
        int ownerDepth = -1;
        while (reader.Read())
        {
            if (reader.Depth > 64) throw new InvalidDataException("轨迹文件嵌套过深。");
            if (reader.NodeType != XmlNodeType.Element) continue;
            if (reader.Depth <= ownerDepth) (ownerDepth, name) = (-1, null);
            string element = reader.LocalName;
            if ((gpx && element == "trk") || (!gpx && element == "Placemark"))
            {
                ownerDepth = reader.Depth;
                continue;
            }
            if (element == "name" && ownerDepth >= 0 && reader.Depth == ownerDepth + 1)
            {
                using var label = reader.ReadSubtree();
                name = XElement.Load(label).Value.Trim();
                continue;
            }
            if (gpx ? element is not ("trkseg" or "rte") : element is not ("LineString" or "Track"))
                continue;
            using var child = reader.ReadSubtree();
            var piece = XElement.Load(child);
            var points = new List<GeoPoint>();
            var times = new List<string?>();
            void Append(GeoPoint p)
            {
                if (++total > 100_000) throw new InvalidDataException("轨迹超过十万个点，请先裁剪文件。");
                points.Add(p);
            }

            string? segmentName = name;
            if (gpx)
            {
                if (element == "rte")
                    segmentName = piece.Elements().FirstOrDefault(e => e.Name.LocalName == "name")?.Value.Trim();
                string tag = element == "rte" ? "rtept" : "trkpt";
                foreach (var pt in piece.Elements().Where(e => e.Name.LocalName == tag))
                {
                    Append(Point(pt.Attribute("lat")?.Value, pt.Attribute("lon")?.Value));
                    times.Add(pt.Elements().FirstOrDefault(e => e.Name.LocalName == "time")?.Value);
                }
            }
            else if (element == "LineString")
            {
                foreach (var coordinates in piece.Elements().Where(e => e.Name.LocalName == "coordinates"))
                    foreach (var tuple in coordinates.Value.Split((char[]?)null, StringSplitOptions.RemoveEmptyEntries))
                    {
                        var parts = tuple.Split(',');
                        if (parts.Length is < 2 or > 3)
                            throw new InvalidDataException("KML 坐标应按经度、纬度和可选海拔排列。");
                        Append(Point(parts[1], parts[0]));
                    }
            }
            else
            {
                foreach (var item in piece.Elements())
                {
                    if (item.Name.LocalName == "when") times.Add(item.Value);
                    if (item.Name.LocalName != "coord") continue;
                    var parts = item.Value.Split((char[]?)null, StringSplitOptions.RemoveEmptyEntries);
                    if (parts.Length is < 2 or > 3)
                        throw new InvalidDataException("KML 轨迹中存在缺失或无效的坐标。");
                    Append(Point(parts[1], parts[0]));
                }
            }
            if (points.Count < 2 || points.All(p => p == points[0])) continue;
            string title = string.IsNullOrWhiteSpace(segmentName) ? (gpx ? "GPX" : "KML") : segmentName;
            if (title.Length > 120) title = title[..120];
            segments.Add(new TrackSegment($"{title} · {segments.Count + 1}", points.ToArray(), Times(times, points.Count)));
        }
        if (segments.Count == 0)
            throw new InvalidDataException("没有找到连续路线。请选择含轨迹段、路径或折线的 GPX / KML 文件。");
        return segments.ToArray();
    }

    private static long Id(string? raw) =>
        long.TryParse(raw, NumberStyles.Integer, CultureInfo.InvariantCulture, out long value)
            ? value : throw new InvalidDataException("OSM 文件中的节点编号无效。");

    private static RoadGraph ReadWays(XmlReader reader)
    {
        if (reader.LocalName != "osm") throw new InvalidDataException("请选择 .osm 格式的 XML 路网文件。");
        var nodes = new Dictionary<long, GeoPoint>();
        var ways = new List<(long[] Ids, bool Track)>();
        int referenceCount = 0;
        var tags = new Dictionary<string, string>();
        var ids = new List<long>();
        while (reader.Read())
        {
            if (reader.NodeType != XmlNodeType.Element || reader.Depth != 1 ||
                reader.LocalName is not ("node" or "way") || reader.GetAttribute("visible") == "false")
                continue;
            bool node = reader.LocalName == "node";
            long nodeId = node ? Id(reader.GetAttribute("id")) : 0;
            var position = node ? Point(reader.GetAttribute("lat"), reader.GetAttribute("lon")) : default;
            tags.Clear();
            ids.Clear();
            if (!reader.IsEmptyElement)
            {
                using var sub = reader.ReadSubtree();
                while (sub.Read())
                {
                    if (sub.NodeType != XmlNodeType.Element || sub.Depth != 1) continue;
                    if (sub.LocalName == "tag" && sub.GetAttribute("k") is string k)
                        tags[k] = sub.GetAttribute("v")?.Trim().ToLowerInvariant() ?? "";
                    if (sub.LocalName == "nd" && !node)
                    {
                        if (++referenceCount > 500_000)
                            throw new InvalidDataException("路网引用节点过多，请缩小导出范围。");
                        ids.Add(Id(sub.GetAttribute("ref")));
                    }
                }
            }
            if (!AllowsFoot(tags)) continue;
            if (node)
            {
                if (nodes.Count >= 250_000) throw new InvalidDataException("路网节点超过 25 万，请缩小导出范围。");
                if (!nodes.TryAdd(nodeId, position)) throw new InvalidDataException("OSM 文件包含重复节点编号。");
            }
            else if (ids.Count > 1 && IsRoad(tags, out bool track))
                ways.Add((ids.ToArray(), track));
        }

        // A missing or restricted node is a cut, never an invitation to join
        // the two bordering nodes directly. Ways may precede nodes in the file.
        var result = new List<WalkWay>();
        foreach (var way in ways)
        {
            int start = 0;
            for (int i = 0; i <= way.Ids.Length; i++)
            {
                if (i < way.Ids.Length && nodes.ContainsKey(way.Ids[i])) continue;
                if (i - start >= 2)
                {
                    var chunk = way.Ids[start..i];
                    result.Add(new WalkWay(chunk, Array.ConvertAll(chunk, id => nodes[id]), way.Track));
                }
                start = i + 1;
            }
        }
        if (result.Count == 0) throw new InvalidDataException("没有找到可步行路径。请确认文件包含道路及其节点坐标。");
        return new RoadGraph(result.ToArray());
    }

    private static bool AllowsFoot(Dictionary<string, string> tags)
    {
        // The undirected graph cannot safely honour conditional or one-sided
        // permissions. Reject unsupported restrictions before a generic foot=yes.
        if (tags.ContainsKey("foot:conditional") || tags.ContainsKey("access:conditional") ||
            tags.ContainsKey("oneway:foot:conditional") ||
            tags.GetValueOrDefault("foot:forward") is not (null or "yes" or "designated" or "permissive") ||
            tags.GetValueOrDefault("foot:backward") is not (null or "yes" or "designated" or "permissive"))
            return false;
        if (tags.TryGetValue("foot", out var foot)) return foot is "yes" or "designated" or "permissive";
        if (tags.TryGetValue("access", out var access) && access is not ("yes" or "public" or "permissive" or "designated"))
            return false;
        return tags.GetValueOrDefault("barrier") is not ("wall" or "fence" or "retaining_wall" or "block");
    }

    private static bool IsRoad(Dictionary<string, string> tags, out bool track)
    {
        track = tags.GetValueOrDefault("leisure") == "track" &&
                tags.GetValueOrDefault("sport") is null or "athletics" or "running" or "multi" or "jogging";
        // The graph is undirected. Exclude foot-specific one-way restrictions.
        if (tags.GetValueOrDefault("area") == "yes" ||
            tags.GetValueOrDefault("oneway:foot") is "yes" or "1" or "-1" or "true" ||
            tags.GetValueOrDefault("highway") is "construction" or "proposed" ||
            tags.GetValueOrDefault("disused") == "yes") return false;
        return track || tags.GetValueOrDefault("highway") switch
        {
            "footway" or "path" or "pedestrian" or "steps" or "living_street" or
            "residential" or "unclassified" or "service" or "track" or "tertiary" or
            "secondary" or "primary" => true,
            "cycleway" or "bridleway" => tags.ContainsKey("foot"),
            _ => false
        };
    }
}
