namespace Track.Core;

public static class Routes
{
    public static RouteCheck Validate(GeoPoint[] area, GeoPoint[] points)
    {
        Boundary boundary;
        try { boundary = new Boundary(area); }
        catch (ArgumentException ex) { return new(false, [], ex.Message); }
        if (points.Length < 2) return new(false, [], "请至少选取两个路线点。");
        if (points.Any(p => !Geo.IsValid(p))) return new(false, [], "路线含有无效坐标。");
        if (points.All(p => p == points[0])) return new(false, [], "路线长度为零，请移动路线点。");
        var outside = new List<int>();
        for (int i = 0; i + 1 < points.Length; i++)
            if (!boundary.Contains(points[i], points[i + 1])) outside.Add(i);
        return outside.Count == 0
            ? new(true, [], "整条路线均在区域内。")
            : new(false, outside.ToArray(), $"有 {outside.Count} 段越界，请绕行或手动修改。");
    }

    public static GeoPoint[] Generate(GeoPoint[] area, RoadGraph roads, GeoPoint[][] extra)
    {
        var graph = new Network(new Boundary(area), roads, extra);
        return graph.FindLoop(tracksOnly: true) ?? graph.FindLoop(tracksOnly: false)
            ?? throw new InvalidOperationException("区内没有连通的闭环，请补画连接段、扩大区域或导入其他步行路网。");
    }

    public static GeoPoint[] Detour(GeoPoint[] area, GeoPoint[] points, RoadGraph roads, GeoPoint[][] extra)
    {
        var boundary = new Boundary(area);
        if (points.Length < 2 || points.Any(p => !Geo.IsValid(p)))
            throw new ArgumentException("请至少选取两个有效的路线点。");
        if (!boundary.Contains(points[0]) || !boundary.Contains(points[^1]))
            throw new ArgumentException("起点或终点在区域外，请先手动移入区域。");

        Network? graph = null;
        var output = new List<GeoPoint> { points[0] };
        for (int i = 0; i < points.Length - 1;)
        {
            if (boundary.Contains(points[i], points[i + 1]))
            {
                output.Add(points[++i]);
                continue;
            }
            // Replace the complete excursion. Keep all in-bounds waypoints,
            // including a turn between two different out-of-bounds chords.
            int end = i + 1;
            while (end < points.Length - 1 && !boundary.Contains(points[end])) end++;
            graph ??= new Network(boundary, roads, extra);
            var path = graph.Between(points[i], points[end]);
            if (path is null)
                throw new InvalidOperationException(
                    $"第 {i + 1} 至 {end + 1} 个点之间没有可达的区内道路。请在两端附近补线并连接路网。");
            foreach (var p in path)
                if (output[^1] != p) output.Add(p);
            if (output[^1] != points[end]) output.Add(points[end]);
            i = end;
        }
        var result = output.ToArray();
        var check = Validate(area, result);
        if (!check.Valid) throw new InvalidOperationException(check.Message);
        return result;
    }

    // Intersections are OSM node IDs, not rounded positions. A bridge crossing
    // a path, for example, does not create an intersection.
    private sealed class Network
    {
        private readonly Boundary _boundary;
        private readonly List<GeoPoint> _points = [];
        private readonly List<Dictionary<int, bool>> _links = [];

        internal Network(Boundary boundary, RoadGraph roads, GeoPoint[][] extra)
        {
            _boundary = boundary;
            var nodes = new Dictionary<long, int>();
            int OsmNode(long id, GeoPoint point)
            {
                if (!nodes.TryGetValue(id, out int v))
                    nodes[id] = v = Add(point);
                else if (_points[v] != point)
                    throw new InvalidDataException("路网节点编号对应多个位置，请核对文件。");
                return v;
            }

            foreach (var way in roads.Ways)
            {
                if (way.Ids.Length != way.Points.Length)
                    throw new InvalidDataException("路网节点与坐标数量不符。");
                for (int i = 1; i < way.Points.Length; i++)
                {
                    var a = way.Points[i - 1];
                    var b = way.Points[i];
                    if (a == b || !boundary.Contains(a, b)) continue;
                    Link(OsmNode(way.Ids[i - 1], a), OsmNode(way.Ids[i], b), way.IsTrack);
                }
            }
            foreach (var line in extra) AddManual(line);
            if (_points.Count == 0)
                throw new InvalidOperationException("区域内没有可用步行路网，请导入 .osm 文件、补画道路或调整区域。");
        }

        private int Add(GeoPoint point)
        {
            _links.Add([]);
            _points.Add(point);
            return _points.Count - 1;
        }

        private void Link(int a, int b, bool track)
        {
            if (a == b) return;
            _links[a][b] = _links[b][a] = track || _links[a].GetValueOrDefault(b);
        }

        private void AddManual(GeoPoint[] line)
        {
            if (line.Length < 2 || Geo.Length(line) == 0)
                throw new ArgumentException("补线至少需要两个不同的点。");
            for (int i = 1; i < line.Length; i++)
                if (!_boundary.Contains(line[i - 1], line[i]))
                    throw new ArgumentException("手工补线存在越界段，请调整后再试。");

            int Endpoint(GeoPoint p)
            {
                int road = Snap(p, 10);
                if (road < 0) return Add(p);
                if (_points[road] == p) return road;
                int endpoint = Add(p);
                Link(road, endpoint, false);
                return endpoint;
            }

            // Only endpoints join a road. Do not snap intermediate bends or
            // independently invent crossings between unrelated paths.
            int first = Endpoint(line[0]);
            int last = line[0] == line[^1] ? first : Endpoint(line[^1]);
            int previous = first;
            for (int i = 1; i < line.Length - 1; i++)
            {
                if (line[i] == _points[previous] || line[i] == line[i + 1]) continue;
                int vertex = Add(line[i]);
                Link(previous, vertex, false);
                previous = vertex;
            }
            Link(previous, last, false);
        }

        // A connector must stay inside the area as well. Split at the nearest
        // point along the edge instead of forcing a user to find an OSM node.
        private int Snap(GeoPoint p, double limitMeters)
        {
            int first = -1, second = -1;
            GeoPoint best = default;
            for (int i = 0; i < _links.Count; i++)
            {
                foreach (int j in _links[i].Keys)
                {
                    if (j <= i) continue;
                    var a = _points[i];
                    var b = _points[j];
                    var q = Geo.Nearest(p, a, b);
                    double distance = Geo.Distance(p, q);
                    if (distance > limitMeters || !_boundary.Contains(p, q)) continue;
                    if (q == p && q == a) return i;
                    if (q == p && q == b) return j;
                    if (!_boundary.Contains(a, q) || !_boundary.Contains(q, b)) continue;
                    (first, second, best, limitMeters) = (i, j, q, distance);
                }
            }
            if (first < 0 || best == _points[first]) return first;
            if (best == _points[second]) return second;
            bool track = _links[first][second];
            _links[first].Remove(second);
            _links[second].Remove(first);
            int inserted = Add(best);
            Link(first, inserted, track);
            Link(inserted, second, track);
            return inserted;
        }

        internal List<GeoPoint>? Between(GeoPoint a, GeoPoint b)
        {
            int start = Snap(a, 25);
            int end = Snap(b, 25);
            if (start < 0 || end < 0) return null;
            var queue = new PriorityQueue<int, double>();
            var costs = new Dictionary<int, double> { [start] = 0 };
            var previous = new Dictionary<int, int>();
            queue.Enqueue(start, 0);
            while (queue.TryDequeue(out int from, out double cost))
            {
                if (cost > costs[from]) continue;
                if (from == end)
                {
                    var path = new List<GeoPoint> { _points[end] };
                    while (from != start)
                    {
                        from = previous[from];
                        path.Add(_points[from]);
                    }
                    path.Reverse();
                    return path;
                }
                foreach (int to in _links[from].Keys)
                {
                    double candidate = cost + Geo.Distance(_points[from], _points[to]);
                    if (costs.TryGetValue(to, out double current) && candidate >= current) continue;
                    costs[to] = candidate;
                    previous[to] = from;
                    queue.Enqueue(to, candidate);
                }
            }
            return null;
        }

        internal GeoPoint[]? FindLoop(bool tracksOnly)
        {
            // A DFS back-edge closes a simple graph cycle. Prefix cross products
            // let us rank candidates by enclosed area without enumerating all
            // paths, even on large networks. Track-only loops have first choice.
            var parent = new int[_points.Count];
            var state = new byte[_points.Count];
            var area = new double[_points.Count];
            int begin = -1, end = -1;
            double largest = 0;
            var origin = _points[0];
            double Cross(int i, int j)
            {
                var a = _points[i];
                var b = _points[j];
                return (a.Lon - origin.Lon) * (b.Lat - origin.Lat) -
                       (a.Lat - origin.Lat) * (b.Lon - origin.Lon);
            }

            var stack = new Stack<(int Id, Dictionary<int, bool>.Enumerator Edges)>();
            for (int start = 0; start < _points.Count; start++)
            {
                if (state[start] != 0) continue;
                parent[start] = -1;
                state[start] = 1;
                stack.Push((start, _links[start].GetEnumerator()));
                while (stack.Count > 0)
                {
                    var (v, edges) = stack.Pop();
                    if (!edges.MoveNext())
                    {
                        state[v] = 2;
                        continue;
                    }
                    stack.Push((v, edges));
                    var (w, isTrack) = edges.Current;
                    if ((tracksOnly && !isTrack) || w == parent[v] || state[w] == 2) continue;
                    if (state[w] == 0)
                    {
                        parent[w] = v;
                        state[w] = 1;
                        area[w] = area[v] + Cross(v, w);
                        stack.Push((w, _links[w].GetEnumerator()));
                        continue;
                    }
                    double enclosed = Math.Abs(area[v] - area[w] + Cross(v, w));
                    if (enclosed > largest)
                        (begin, end, largest) = (w, v, enclosed);
                }
            }
            if (begin < 0) return null;
            var loop = new List<GeoPoint> { _points[begin] };
            for (int v = end; v != begin; v = parent[v]) loop.Add(_points[v]);
            loop.Add(_points[begin]);
            return loop.ToArray();
        }
    }
}
