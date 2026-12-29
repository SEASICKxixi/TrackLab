using System.Text;
using System.Text.Json;

namespace Track.Core;

public static class ProjectStore
{
    public static readonly JsonSerializerOptions Json = new(JsonSerializerDefaults.Web)
    {
        MaxDepth = 36, Encoder = System.Text.Encodings.Web.JavaScriptEncoder.UnsafeRelaxedJsonEscaping
    };
    public const int MaxBytes = 80 * 1024 * 1024;

    public static TrackProject Parse(JsonElement value)
    {
        if (value.ValueKind != JsonValueKind.Object || !value.TryGetProperty("area", out _) ||
            !value.TryGetProperty("points", out _) || !value.TryGetProperty("settings",out _))
            throw new InvalidDataException("未找到测试项目的区域、路线或参数。");
        var p = value.Deserialize<TrackProject>(Json) ?? throw new InvalidDataException("测试项目为空。");
        if(p.Name is null || p.Name.Length>256 || p.Settings==null || p.Extra==null ||
            p.Area==null || p.Points==null || p.Area.Length>20000 || p.Points.Length>250000 ||
            p.Settings.Segments==null || p.Settings.Segments.Any(l=>l==null) ||
            p.Extra.Any(l=>l==null) || p.Roads is { Ways:null })
            throw new InvalidDataException("测试项目结构无效或范围过大。");
        static void Validate(GeoPoint[] line)
        {
            if(line.Any(p=> !Geo.IsValid(p)))
                throw new InvalidDataException("坐标超出范围。");
        }
        Validate(p.Area); Validate(p.Points);
        foreach(var line in p.Extra) Validate(line);
        if(p.Roads!=null)
            foreach(var w in p.Roads.Ways)
            {
                if(w==null || w.Points==null || w.Ids==null || w.Points.Length!=w.Ids.Length)
                    throw new InvalidDataException("路网节点与坐标不匹配。");
                Validate(w.Points);
            }
        return p;
    }

    public static JsonElement Open(string path)
    {
        using var stream = File.OpenRead(path);
        if(stream.Length>MaxBytes) throw new InvalidDataException("项目超过 80 MiB，请先缩小路网范围。");
        using var doc = JsonDocument.Parse(stream, new JsonDocumentOptions {MaxDepth=36});
        var data = doc.RootElement;
        if(!data.TryGetProperty("format", out var fmt) || fmt.GetString()!="tracklab-1" ||
            !data.TryGetProperty("project",out var value))
            throw new InvalidDataException("不是受支持的 TrackLab 项目。");
        Parse(value);
        return value.Clone();
    }

    public static void Save(string path, JsonElement value)
    {
        Parse(value);
        Write(path, new { format="tracklab-1",project=value });
    }

    // Replace only after flushing the complete new document alongside the destination.
    public static void Write(string path,object data)
    {
        var temp = path + "." + Guid.NewGuid().ToString("N") + ".tmp";
        try
        {
            using(var stream = new FileStream(temp,FileMode.CreateNew,FileAccess.Write,FileShare.None))
            {
                JsonSerializer.Serialize(stream,data,Json);
                if(stream.Length>MaxBytes) throw new InvalidDataException("文件超过 80 MiB，请缩小路网范围。");
                stream.Flush(true);
            }
            File.Move(temp,path,true);
        }
        finally { if(File.Exists(temp)) File.Delete(temp); }
    }
}
