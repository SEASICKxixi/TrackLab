using System.Diagnostics;
using System.IO;
using System.Text.Json;
using System.Windows;
using System.Windows.Media;
using Microsoft.Web.WebView2.Core;
using Microsoft.Web.WebView2.Wpf;
using Microsoft.Win32;
using Track.Core;

namespace Track.App;

internal static class Program
{
    [STAThread]
    public static int Main(string[] args)
    {
        var app = new Application();
        return app.Run(new MainWindow(args.Contains("--self-test")));
    }
}

internal sealed class MainWindow : Window
{
    private const string Home = "https://tracklab.local/index.html";
    private const string Copyright = "https://www.openstreetmap.org/copyright";
    private readonly WebView2 browser = new();
    private readonly Playback playback = new();
    private readonly bool verify;
    private bool closed, dirty;

    public MainWindow(bool verify)
    {
        this.verify=verify;
        Title = "TrackLab  ·  运动模拟工具";
        Background = new SolidColorBrush(Color.FromRgb(18,47,64));
        MinWidth = Math.Min(1000,SystemParameters.WorkArea.Width);
        MinHeight = Math.Min(700,SystemParameters.WorkArea.Height);
        Width = Math.Min(1280,SystemParameters.WorkArea.Width);
        Height = Math.Min(840,SystemParameters.WorkArea.Height);
        WindowStartupLocation = WindowStartupLocation.CenterScreen;
        Content = browser;
        if(verify) {ShowInTaskbar=false; ShowActivated=false; Opacity=0;}
        Loaded += async (_,_)=> await Init();
        Closing += (_,e) =>
        {
            if(!verify && (dirty || playback.Current.State is "running" or "paused" or "disconnected"))
                e.Cancel = MessageBox.Show(this,"退出将停止当前回放，未保存的更改也会丢失。确定退出？",
                    "退出 TrackLab",MessageBoxButton.YesNo,MessageBoxImage.Question,MessageBoxResult.No)!=MessageBoxResult.Yes;
        };
        Closed += (_,_)=>{closed=true; playback.Dispose(); browser.Dispose();};
    }

    private async Task Init()
    {
        try
        {
            var folder=Path.Combine(AppContext.BaseDirectory,"Web");
            if(!File.Exists(Path.Combine(folder,"index.html"))) throw new IOException("请将程序与 Web 文件夹一起完整解压后再启动。");
            var dataDir=Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData),
                "TrackLab",verify?"WebView2-Test":"WebView2");
            var env=await CoreWebView2Environment.CreateAsync(null,dataDir);
            await browser.EnsureCoreWebView2Async(env);
            var web=browser.CoreWebView2;
            web.Settings.AreDevToolsEnabled=false;
            web.Settings.AreDefaultContextMenusEnabled=false;
            web.Settings.AreBrowserAcceleratorKeysEnabled=false;
            web.Settings.IsStatusBarEnabled=false;
            web.Settings.IsPasswordAutosaveEnabled=false;
            web.Settings.IsGeneralAutofillEnabled=false;
            web.Settings.IsZoomControlEnabled=false;
            web.Settings.UserAgent += " TrackLab/1.0 (Windows desktop route tester)";
            web.SetVirtualHostNameToFolderMapping("tracklab.local",folder,CoreWebView2HostResourceAccessKind.DenyCors);
            web.NavigationStarting += (_,e)=>{
                if(e.Uri!=Home){e.Cancel=true; if(e.IsUserInitiated) OpenCredit(e.Uri);}
            };
            web.NewWindowRequested += (_,e)=>{e.Handled=true;if(e.IsUserInitiated) OpenCredit(e.Uri);};
            web.PermissionRequested += (_,e)=>e.State=CoreWebView2PermissionState.Deny;
            web.DownloadStarting += (_,e)=>e.Cancel=true;
            web.WebMessageReceived += async (_,e)=>{
                if (e.Source==Home) await Message(e.WebMessageAsJson);
            };
            playback.Changed += update=> Dispatcher.InvokeAsync(()=>Post(new { @event="progress", data=update }));
            if(verify) web.NavigationCompleted+= async (_,e)=> await Smoke.Run(this,web,e.IsSuccess);
            web.Navigate(Home);
        }
        catch(Exception ex)
        {
            if(verify){Console.Error.WriteLine(ex);Application.Current.Shutdown(2);return;}
            if(!closed)
            {
                MessageBox.Show(this,"无法加载桌面窗口，请检查 WebView2 运行时和程序文件是否完整。\n"+ex.Message,
                    "TrackLab",MessageBoxButton.OK,MessageBoxImage.Error);
                Close();
            }
        }
    }

    private static void OpenCredit(string url)
    {
        if(url==Copyright || url==Copyright+"/")
            try { OpenUrl(Copyright); } catch (System.ComponentModel.Win32Exception) { }
    }
    private static void OpenUrl(string url)=>Process.Start(new ProcessStartInfo(url){UseShellExecute=true});

    private void Post(object obj)
    {
        if(!closed && browser.CoreWebView2!=null)
            browser.CoreWebView2.PostWebMessageAsJson(JsonSerializer.Serialize(obj,ProjectStore.Json));
    }

    private async Task Message(string body)
    {
        long id=0;
        try
        {
            using var json=JsonDocument.Parse(body,new JsonDocumentOptions {MaxDepth=40});
            var root=json.RootElement;
            id=root.GetProperty("id").GetInt64();
            if(body.Length>ProjectStore.MaxBytes) throw new InvalidDataException("本次数据过大，请先缩小路网范围。");
            var op=root.GetProperty("op").GetString();
            root.TryGetProperty("data",out var data);
            if(op=="dirty"){dirty=data.GetProperty("dirty").GetBoolean();return;}
            var result=await Execute(op,data);
            Post(new { id,ok=true,data=result });
        }
        catch(Exception ex)
        {
            var error=ex is JsonException ? "文件格式或运动参数无效，请检查各项输入。" : ex.Message;
            Post(new { id,ok=false,error });
        }
    }

    private string? ChooseFile(string title,string filter)
    {
        var dlg=new OpenFileDialog{Title=title, Filter=filter,Multiselect=false,CheckFileExists=true};
        return dlg.ShowDialog(this)==true?dlg.FileName:null;
    }

    private string? ChooseOutput(string title,string suffix,string name)
    {
        var dlg=new SaveFileDialog{Title=title,Filter=$"{title}|*{suffix}",FileName=name,
            DefaultExt=suffix,AddExtension=true,OverwritePrompt=true};
        if(dlg.ShowDialog(this)!=true) return null;
        if(!dlg.FileName.EndsWith(suffix,StringComparison.OrdinalIgnoreCase))
            throw new ArgumentException("请选择 "+suffix+" 类型的文件。");
        return dlg.FileName;
    }

    private async Task<object?> Execute(string? op,JsonElement data)
    {
        const string fileType="TrackLab 项目";
        switch(op)
        {
            case "ready": return new {version="1.0.0"};
            case "demo": return Example.Stadium();
            case "open":
            {
                var path=ChooseFile("打开项目",fileType+"|*.tracklab");
                return path==null ? null : await Task.Run(()=>ProjectStore.Open(path));
            }
            case "save":
            {
                var path=ChooseOutput(fileType,".tracklab","运动测试.tracklab");
                if(path!=null) await Task.Run(()=>ProjectStore.Save(path,data.GetProperty("project")));
                return path;
            }
            case "report":
            {
                var report=await playback.Report();
                var path=ChooseOutput("回放摘要",".json",$"TrackLab-{DateTime.Now:yyyyMMdd-HHmmss}.json");
                if(path!=null) await Task.Run(()=>ProjectStore.Write(path,report));
                return path;
            }
            case "import":
            {
                var path=ChooseFile("导入轨迹","GPX 或 KML 文件|*.gpx;*.kml");
                return path==null?null:await Task.Run(()=>Imports.ReadTracks(path));
            }
            case "osm":
            {
                var path=ChooseFile("导入步行路网","OpenStreetMap XML|*.osm;*.xml");
                return path==null?null:await Task.Run(()=>Imports.ReadOsm(path));
            }
            case "export":
            {
                var bounds=data.GetProperty("bounds");
                double Coord(string k,double limit)
                {
                    var v=bounds.GetProperty(k).GetDouble();
                    return Math.Abs(v)<=limit ? v:throw new ArgumentException("范围无效");
                }
                double south=Coord("south",90),north=Coord("north",90),west=Coord("west",180),east=Coord("east",180);
                if(north<=south || east<=west) throw new ArgumentException("请先圈定有效范围。");
                var url=FormattableString.Invariant($"https://www.openstreetmap.org/export?bbox={west:F7},{south:F7},{east:F7},{north:F7}");
                OpenUrl(url);return true;
            }
            case "status":return playback.Current;
            case "devices":return await Emulator.Devices();
            case "pause":case "resume":case "stop":return await playback.Command(op);
            case "start":
            {
                var timeline=await Task.Run(()=>new Timeline(ProjectStore.Parse(data.GetProperty("project"))));
                return await playback.Start(timeline,data.GetProperty("device").GetString()??"preview");
            }
            case "plan":case "generate":case "detour":case "check":
                return await Task.Run<object>(()=>{
                    var p=ProjectStore.Parse(data.GetProperty("project"));
                    var roads=p.Roads??new RoadGraph([]);
                    if(op=="generate")return Routes.Generate(p.Area,roads,p.Extra);
                    if(op=="detour")return Routes.Detour(p.Area,p.Points,roads,p.Extra);
                    if(op=="plan")return new Timeline(p).Info;
                    var check=Routes.Validate(p.Area,p.Points);
                    return new{check.Valid,check.Outside,check.Message,length=Geo.Length(p.Points),closed=Timeline.IsClosed(p.Points)};
                });
            default:throw new InvalidOperationException("不支持的窗口操作。");
        }
    }
}
