using Track.Core;

namespace Track.Tests;

/// <summary>All fixtures use synthetic coordinates. No device or network access.</summary>
public static class RouteChecks
{
    // Work in metres near the equator to make gaps and snap distances legible.
    private static GeoPoint P(double x, double y) => new(y / 111195.0802335329, x / 111195.0802335329);
    private static readonly GeoPoint[] Box = [P(-100, -80), P(100, -80), P(100, 80), P(-100, 80)];
    private static readonly GeoPoint[] Notched =
        [Box[0], Box[1], Box[2], P(20, 80), P(20, 0), P(-20, 0), P(-20, 80), Box[3]];

    private static void Check(bool condition, string name)
    {
        if (!condition) throw new InvalidOperationException("路线检查未通过：" + name);
    }

    private static void Reject<T>(Action action, string name) where T : Exception
    {
        try { action(); }
        catch (T e) when (!string.IsNullOrWhiteSpace(e.Message)) { return; }
        throw new InvalidOperationException("未拦截异常输入：" + name);
    }

    public static void Run()
    {
        CheckBoundary();
        CheckGraph();
        CheckDetour();
        CheckImports();
        Console.WriteLine("路线检查通过（边界、路网、绕行、补线、GPX、KML、OSM）。");
    }

    private static void CheckBoundary()
    {
        var a = P(-60, 40);
        var b = P(60, 40);
        Check(Math.Abs(Geo.Distance(a, b) - 120) < .001, "以米为单位计算弧长");
        Check(Geo.Distance(new(70, 0), new(70, .001)) is > 37 and < 39, "高纬度下的经度换算");
        var blocked = Routes.Validate(Notched, [a, b]);
        Check(!blocked.Valid && blocked.Outside.SequenceEqual([0]), "凹形边界两端点都在内部、线段越界");
        Check(Routes.Validate(Notched, [a,P(-60,0),P(60,0),b]).Valid, "沿边界通行");
        Check(Routes.Validate(Notched, [a,a,P(-60,-40)]).Valid, "允许有时间的停顿点");
        Check(Routes.Validate(Notched, [a,P(-60,-40),P(60,-40),b,a]).Outside.SequenceEqual([3]),
            "末段闭合线也要检查");
        Check(!Routes.Validate(Box,[a,a]).Valid, "零长度");
        Check(!Routes.Validate([], [a,b]).Valid, "未圈区");
        Check(!Routes.Validate([a,a,a], [a,b]).Valid, "重复顶点");
        Check(!Routes.Validate([Box[0],Box[2],Box[1],Box[3]], [a,b]).Valid, "自交边界");
        Check(!Routes.Validate(Box, [a, new(double.NaN,0)]).Valid, "非有限坐标");
        Check(!Routes.Validate([new(1,179), new(2,-179), new(0,-179)], [a,b]).Valid, "跨日期线");
    }

    private static void CheckGraph()
    {
        var a = P(-70,40); var b = P(70,40); var c = P(70,-40); var d = P(-70,-40);
        var open = new RoadGraph([new([1,2,3,4],[a,b,c,d])]);
        Reject<InvalidOperationException>(() => Routes.Generate(Box,open,[]), "路网无闭环");
        var closed = Routes.Generate(Box, open, [[d,a]]);
        Check(closed.Length == 5 && closed[0] == closed[^1] &&
            Math.Abs(Geo.Length(closed)-440) < .01, "手工补齐缺失的一边");
        var partial = Routes.Generate(Box,open,[[P(-40,38),P(-40,-38)]]);
        Check(partial[0] == partial[^1] && Math.Abs(Geo.Length(partial)-380)<.01,
            "补线端点靠近边的中点时，拆分原边并接入");
        Reject<ArgumentException>(() => Routes.Generate(Box,open,[[P(-60,-40),P(100,90),a]]),
            "越界补线");
        var disjoint = new RoadGraph([new([1,2,3,4,5],[a,b,c,d,a])]);
        Reject<InvalidOperationException>(() => Routes.Generate(Box,disjoint,[]),
            "坐标重叠但没有共用节点的道路不能自行连接");
        var track = new WalkWay([10,11,12,13,10],
            [P(-20,20),P(20,20),P(20,-20),P(-20,-20),P(-20,20)],true);
        var roads = new RoadGraph([new([1,2,3],[a,b,c]),new([3,4,1],[c,d,a]),track]);
        var result = Routes.Generate(Box,roads,[]);
        Check(Math.Abs(Geo.Length(result)-160) < .01 && Routes.Validate(Box,result).Valid,
            "优先跑道");
        var justManual = Routes.Generate(Box, new([]), [[a,b,c,d,a]]);
        Check(justManual[0] == justManual[^1], "无文件时允许手画闭环");
        Reject<InvalidOperationException>(() => Routes.Generate(Notched, new([]), []), "无可用道路");
    }

    private static void CheckDetour()
    {
        var a = P(-70,40); var b = P(70,40);
        var c = P(-70,-15); var d = P(70,-15);
        var roads = new RoadGraph([
            new([1,2],[a,b]), // both endpoints are in the region, but the chord crosses the notch
            new([1,3,4,2],[a,c,d,b]),
            new([1,5,6,2],[a,P(-90,-65),P(90,-65),b])
        ]);
        var repaired = Routes.Detour(Notched,[a,b],roads,[]);
        Check(repaired.SequenceEqual([a,c,d,b]) && Routes.Validate(Notched,repaired).Valid,
            "区内最短替代连接");
        var first = P(-80,45); var last = P(80,45);
        var original = new[] {first,a,P(-10,45),P(10,45),b,last};
        var saved = original.ToArray();
        var many = Routes.Detour(Notched,original,roads,[]);
        Check(many.SequenceEqual([first,a,c,d,b,last]) && original.SequenceEqual(saved),
            "多个连续越界点合并绕行，保留正常段及输入");
        var sides = new RoadGraph([new([1,3],[a,c]),new([2,4],[b,d])]);
        Reject<InvalidOperationException>(()=>Routes.Detour(Notched,[a,b],sides,[]), "路网断开");
        var linked = Routes.Detour(Notched,[a,b],sides,[[c,d]]);
        Check(linked.SequenceEqual([a,c,d,b]), "补齐断开的路网后可绕行");
        Reject<ArgumentException>(() => Routes.Detour(Notched,[P(0,40),b],roads,[]), "起点越界");
        Check(Routes.Detour(Box,[a,b],new([]),[]).SequenceEqual([a,b]), "合法路段无需路网");
    }

    private static void CheckImports()
    {
        var temp = Path.Combine(Path.GetTempPath(), "TrackLab-" + Guid.NewGuid().ToString("N") + ".xml");
        string Write(string xml) { File.WriteAllText(temp,xml); return temp; }
        try
        {
            var gpx = Imports.ReadTracks(Write("""
                <gpx xmlns="http://www.topografix.com/GPX/1/1" version="1.1">
                  <trk><name>单圈测试</name>
                    <trkseg>
                      <trkpt lat="0" lon="0"><time>2025-01-01T00:00:00Z</time></trkpt>
                      <trkpt lat="0" lon="0"><time>2025-01-01T08:00:10+08:00</time></trkpt>
                      <trkpt lat="0" lon="0.0001"><time>2025-01-01T00:00:15.25Z</time></trkpt>
                    </trkseg>
                    <trkseg><trkpt lat="1" lon="2"/><trkpt lat="1" lon="2.01"/></trkseg>
                  </trk>
                  <rte><name>独立路线</name>
                    <rtept lat="1" lon="3"><time>2025-01-01T01:00:00Z</time></rtept>
                    <rtept lat="2" lon="4"><time>2025-01-01T00:00:00Z</time></rtept>
                  </rte>
                </gpx>
                """));
            Check(gpx.Length == 3 && gpx[0].Name.StartsWith("单圈测试") &&
                gpx[2].Name.StartsWith("独立路线"), "GPX 分段和路径名称");
            Check(gpx[0].Seconds?.SequenceEqual([0d,10d,15.25d]) == true &&
                gpx[0].Points[0] == gpx[0].Points[1], "时区、停顿与小数秒");
            Check(gpx[1].Seconds == null && gpx[2].Seconds == null &&
                gpx[1].Points[0] == new GeoPoint(1,2), "缺失及倒序时间不破坏轨迹");
            var duplicateTime = Imports.ReadTracks(Write("""
                <gpx><trk><trkseg>
                  <trkpt lat="1" lon="0"><time>2025-01-01T00:00:00Z</time></trkpt>
                  <trkpt lat="1" lon="1"><time>2025-01-01T00:00:00Z</time></trkpt>
                </trkseg></trk></gpx>
                """));
            Check(duplicateTime[0].Seconds == null && duplicateTime[0].Points.Length == 2,
                "重复时间禁用原速回放，保留几何");
            var kml = Imports.ReadTracks(Write("""
                <kml xmlns="http://www.opengis.net/kml/2.2" xmlns:gx="http://www.google.com/kml/ext/2.2">
                  <Document><Placemark><name>测试路线</name>
                    <LineString><coordinates>2,1,0 3,4</coordinates></LineString>
                    <gx:MultiTrack>
                      <gx:Track>
                        <when>2025-01-01T00:00:00Z</when><when>2025-01-01T00:01:00Z</when>
                        <gx:coord>10 5 0</gx:coord><gx:coord>11 6 0</gx:coord>
                      </gx:Track>
                      <gx:Track>
                        <when>2025-01-01T00:00:00Z</when>
                        <gx:coord>12 7 0</gx:coord><gx:coord>13 8 0</gx:coord>
                      </gx:Track>
                    </gx:MultiTrack>
                  </Placemark></Document>
                </kml>
                """));
            Check(kml.Length == 3 && kml[0].Points.SequenceEqual([new GeoPoint(1,2),new GeoPoint(4,3)]) &&
                kml[0].Seconds == null, "KML 折线经度在先");
            Check(kml[1].Seconds?.SequenceEqual([0d,60d]) == true && kml[2].Seconds == null &&
                kml[2].Points[0] == new GeoPoint(7,12), "gx:MultiTrack 逐段读取，校验时间数量");
            var network = Imports.ReadOsm(Write("""
                <osm version="0.6">
                  <way id="1"><nd ref="1"/><nd ref="2"/><nd ref="3"/><nd ref="4"/><nd ref="5"/><nd ref="6"/><nd ref="7"/><nd ref="8"/><tag k="highway" v="path"/></way>
                  <way id="2"><nd ref="1"/><nd ref="2"/><nd ref="4"/><nd ref="1"/><tag k="leisure" v="track"/><tag k="sport" v="athletics"/></way>
                  <way id="3"><nd ref="1"/><nd ref="5"/><tag k="highway" v="footway"/><tag k="foot" v="no"/></way>
                  <way id="4"><nd ref="1"/><nd ref="5"/><tag k="leisure" v="track"/><tag k="area" v="yes"/></way>
                  <way id="5"><nd ref="1"/><nd ref="5"/><tag k="highway" v="path"/><tag k="access" v="private"/></way>
                  <way id="6"><nd ref="1"/><nd ref="5"/><tag k="highway" v="path"/><tag k="foot" v="yes"/><tag k="foot:backward" v="no"/></way>
                  <node id="1" lat="0" lon="0"/><node id="2" lat="0.0001" lon="0"/>
                  <node id="3" lat="0" lon="0.0002"><tag k="foot" v="no"/></node>
                  <node id="4" lat="0.0001" lon="0.0001"/><node id="5" lat="0.0002" lon="0.0001"/>
                  <node id="7" lat="0.0001" lon="-0.0001"/><node id="8" lat="0.0002" lon="-0.0002"/>
                </osm>
                """));
            Check(network.Ways.Length == 4 && network.Ways[0].Ids.SequenceEqual([1L,2L]) &&
                network.Ways[1].Ids.SequenceEqual([4L,5L]) && network.Ways[2].Ids.SequenceEqual([7L,8L]) &&
                network.Ways[3].IsTrack, "OSM 缺点、禁行与封闭区域不被错误连接");
            Check(Routes.Generate(Box,network,[]).Length == 4, "导入路网生成测试环线");
            Reject<InvalidDataException>(() => Imports.ReadOsm(Write("<osm/>")), "空路网");
            Reject<InvalidDataException>(() => Imports.ReadTracks(Write("<kml><LineString><coordinates>2,100 1,2</coordinates></LineString></kml>")), "错误坐标");
            Reject<InvalidDataException>(() => Imports.ReadTracks(Write("<gpx><trk>")), "损坏的 XML");
            Reject<InvalidDataException>(() => Imports.ReadTracks(Write("""
                <!DOCTYPE gpx><gpx><rte><rtept lat="1" lon="2"/><rtept lat="1" lon="3"/></rte></gpx>
                """)), "拒绝带 DTD 的有效路线");
        }
        finally { File.Delete(temp); }
    }
}
