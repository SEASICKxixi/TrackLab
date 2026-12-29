using System.Text.Json;
using Track.Core;
using Track.Tests;

if (args is ["--test-device",var device])
{
    // Intentionally runs only the offline stadium fixture on the isolated test AVD.
    var avd=await Emulator.Verify(device,CancellationToken.None);
    if (avd!="TrackLab_API30") throw new InvalidOperationException("请选择专用 TrackLab_API30 测试环境。");
    var fixture=new Timeline(Example.Stadium());
    using var player=new Playback();
    await player.Start(fixture,device);
    while (player.Current.State=="running") await Task.Delay(100);
    Console.WriteLine(JsonSerializer.Serialize(await player.Report(),ProjectStore.Json));
    if (player.Current.State!="completed") throw new Exception(player.Current.Message);
    return;
}

void Check(bool ok,string title)
{
    if(!ok) throw new Exception("FAIL: "+title);
    Console.WriteLine("PASS: "+title);
}
void Reject(Action action, string title)
{
    try { action(); }
    catch(Exception e) when(e is ArgumentException or InvalidDataException)
    { Check(true,title); return; }
    throw new Exception("should reject: "+title);
}
static bool Close(double value,double expected,double tolerance=.001)=> Math.Abs(value-expected) < tolerance;
RouteChecks.Run();
Check(true,"route suite");
var project=Example.Stadium();
var steady=new Timeline(project);
Check(steady.Info.Closed && Close(steady.Info.Length,400) && Close(steady.Info.Duration,144),"400 m / 144 s");
Check(Geo.Distance(steady.At(0).Position,steady.At(144).Position)<.002,"finish at start");
Check(Close(steady.At(72).Distance,200)&&steady.At(72).Position.Lat<0,"half loop and orientation");
var generated=Routes.Generate(project.Area,project.Roads!,[]);
Check(Close(Geo.Length(generated),400) && generated[0]==generated[^1],"generate track from demo");
foreach(var pair in new[]{"paceTime","paceDistance","distanceTime"})
{
    var settings=new Settings{Pair=pair,Distance=2400,Pace=360,Duration=864};
    var t=new Timeline(project with {Settings=settings});
    Check(Close(t.Info.Duration,864) && Close(t.Info.Distance,2400)&&Close(t.Info.Pace,360)&&Close(t.Info.Laps,6),pair);
}
var lastPart = new Timeline(project with {Settings=new(){Pair="paceTime",Pace=360,Duration=900}});
Check(Close(lastPart.Info.Laps,6.25)&&Close(lastPart.At(900).Distance,2500)&&
      Geo.Distance(steady.At(36).Position,lastPart.Info.End)<.005,"partial lap");
foreach(int p in new[]{180,720})
    Check(Close(Timeline.Targets(new(){Pace=p}).Pace,p),"pace limit: "+p);
foreach(int p in new[]{0,-100,179,721})
    Reject(()=>Timeline.Targets(new(){Pace=p}),"reject pace: "+p);
Reject(()=>new Timeline(project with {Points=project.Points[..10]}),"open line not long enough");
Reject(()=>new Timeline(project with {Settings=new(){Mode="segments",Segments=[new(200,360)]}}),"conflicting segments");
var legs = new Timeline(project with {Settings=new(){Mode="segments",Distance=2000,Pace=360,Segments=[new(1000,420),new(1000,300)]}});
Check(Close(legs.At(210).Distance,500)&&Close(legs.At(420).Pace,300)&&Close(legs.At(570).Distance,1500)&&Close(legs.Info.Duration,720),"per-segment pace");
var file=project with { Settings=new(){Mode="original"},Points=[project.Points[0], project.Points[1], project.Points[1], project.Points[2]],Seconds=[0,12,22,23] };
var original=new Timeline(file);
Check(Close(original.At(13).Distance,original.At(22).Distance)&&original.At(14).Pace==0&&original.Info.Warning.Length>0,"file pause");
Reject(()=>new Timeline(file with {Seconds=null}),"missing time");
Reject(()=>new Timeline(file with {Seconds=[0,12,11,23]}),"reversed time");
Reject(()=>new Timeline(file with {Seconds=[0,12,12,23]}),"duplicate time");
var temp=Path.Combine(Path.GetTempPath(),"TrackLab-中文-"+Guid.NewGuid().ToString("N")+".tracklab");
try
{
    var doc=JsonSerializer.SerializeToElement(project,ProjectStore.Json);
    ProjectStore.Save(temp,doc);
    var stored=ProjectStore.Parse(ProjectStore.Open(temp));
    Check(stored.Points.SequenceEqual(project.Points)&&stored.Name==project.Name&&stored.Roads!.Ways.Length==1,"project round trip with Chinese name");
    ProjectStore.Save(temp,JsonSerializer.SerializeToElement(file,ProjectStore.Json));
    Check(ProjectStore.Parse(ProjectStore.Open(temp)).Seconds!.SequenceEqual(file.Seconds!),"replace, retain timestamps");
}
finally { if(File.Exists(temp))File.Delete(temp); }
using var playback=new Playback();
var shortRun=new Timeline(project with {Settings=new(){Distance=3,Pace=360}});
await playback.Start(shortRun,"preview");
await Task.Delay(280);
var paused=await playback.Command("pause");
await Task.Delay(300);
Check(paused.State=="paused"&&paused.Elapsed>0&&playback.Current==paused,"pause freezes clock");
await playback.Command("resume");
await Task.Delay(1300);
Check(playback.Current.State=="completed"&&Close(playback.Current.Distance,3),"resume completes");
await playback.Start(steady,"preview");
var stopped=await playback.Command("stop");
await Task.Delay(250);
Check(stopped.State=="stopped"&&playback.Current==stopped,"stop freezes updates");
string report=JsonSerializer.Serialize(await playback.Report(),ProjectStore.Json);
Check(!report.Contains("lon")&&!report.Contains("lat")&&!report.Contains("position"),"summary does not export raw coordinates");
try {await Emulator.Verify("physical-device",CancellationToken.None);throw new Exception("accepted non-emulator");}
catch(InvalidOperationException){ Check(true,"only emulators accepted"); }
Console.WriteLine("All local checks passed.");
