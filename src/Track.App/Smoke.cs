using Microsoft.Web.WebView2.Core;
using System.IO;
using System.Windows;

namespace Track.App;

/// <summary>Exercise the bundled WebView with the real native bridge, offline fixture only.</summary>
internal static class Smoke
{
    public static async Task Run(MainWindow owner,CoreWebView2 web,bool loaded)
    {
        int result=1;
        try
        {
            if(!loaded) throw new InvalidOperationException("Navigation failed");
            async Task Wait(string condition)
            {
                for(int i=0;i<100;i++)
                {
                    if(await web.ExecuteScriptAsync("Boolean("+condition+")")=="true")return;
                    await Task.Delay(100);
                }
                throw new TimeoutException(condition+": "+await web.ExecuteScriptAsync("document.body.innerText"));
            }
            await Wait("!document.getElementById('start').disabled");
            await Task.Delay(500);
            await Wait("document.getElementById('duration').value==='2:24' && document.getElementById('distance').value==='400'");
            await using(var image=File.Create("tracklab-ui.png"))
                await web.CapturePreviewAsync(CoreWebView2CapturePreviewImageFormat.Png,image);
            await web.ExecuteScriptAsync("document.getElementById('generate').click()");
            await Wait("!document.getElementById('start').disabled && document.getElementById('lapValue').textContent==='400 米'");
            await web.ExecuteScriptAsync("""
                (() => {
                  const field=document.getElementById('distance');
                  field.value='600';
                  field.dispatchEvent(new Event('input'));
                })()
                """);
            await Wait("document.getElementById('duration').value==='3:36' && document.querySelector('.map-pin.finish')!==null");
            await web.ExecuteScriptAsync("document.getElementById('reset').click()");
            await web.ExecuteScriptAsync("document.querySelector('[data-mode=segments]').click()");
            await Wait("!document.getElementById('start').disabled && document.getElementById('sumSegments').textContent.includes('2:24')");
            await web.ExecuteScriptAsync("document.querySelector('[data-mode=original]').click()");
            await Wait("document.getElementById('start').disabled && document.getElementById('checkText').textContent.includes('原始时间')");
            await web.ExecuteScriptAsync("document.getElementById('fixMode').click()");
            await Wait("!document.getElementById('start').disabled && document.getElementById('duration').value==='2:24'");
            await web.ExecuteScriptAsync("document.getElementById('start').click()");
            await Wait("!document.getElementById('stop').disabled && document.getElementById('progress').value>0");
            await web.ExecuteScriptAsync("document.getElementById('start').click()");
            await Wait("document.getElementById('start').innerText.includes('继续')||document.getElementById('runState').innerText.includes('暂停')");
            await web.ExecuteScriptAsync("document.getElementById('stop').click()");
            await Wait("document.getElementById('stop').disabled && !document.getElementById('report').disabled");
            if(Environment.GetCommandLineArgs().Contains("--guide"))
                await CaptureGuide(web,Wait);
            File.WriteAllText("tracklab-ui-test.txt","PASS: map, generate, partial lap, modes, timing, start/pause/stop, report button.\n"+await web.ExecuteScriptAsync("document.body.innerText"));
            result=0;
        }
        catch(Exception ex){File.WriteAllText("tracklab-ui-test.txt",ex.ToString());}
        finally{Application.Current.Shutdown(result);}
    }

    // Optional UI regression with a real local AVD. Cancel at the confirmation
    // dialog so even the guide capture never sends coordinates to a device.
    private static async Task CaptureGuide(CoreWebView2 web,Func<string,Task> wait)
    {
        async Task Capture(string name)
        {
            await Task.Delay(340);
            await using var image=File.Create("guide-"+name+".png");
            await web.CapturePreviewAsync(CoreWebView2CapturePreviewImageFormat.Png,image);
        }
        Task<string> Click(string id)=>web.ExecuteScriptAsync($"document.getElementById('{id}').click()");
        await Click("reset");
        await wait("!document.getElementById('start').disabled");
        await Click("editRoute");
        await wait("document.getElementById('modal').open");
        await web.ExecuteScriptAsync("document.querySelector('#modalBody button').click()");
        await wait("!document.getElementById('drawPanel').hidden && !document.getElementById('cancelEdit').disabled");
        await Capture("area");
        await Click("cancelEdit");
        await web.ExecuteScriptAsync("document.querySelector('[data-mode=segments]').click()");
        await wait("!document.getElementById('start').disabled");
        await Capture("segments");
        await Click("reset");
        await wait("!document.getElementById('start').disabled");
        await Click("deviceTop");
        const string device = "[...document.querySelectorAll('#modalBody button')].find(b=>b.innerText.includes('emulator-5580'))";
        await wait("document.getElementById('modal').open && "+device);
        await Capture("devices");
        await web.ExecuteScriptAsync(device+".click()");
        await wait("!document.getElementById('start').disabled && document.getElementById('start').innerText.includes('开始回放')");
        await Capture("selected");
        await Click("start");
        await wait("document.getElementById('modal').open && document.getElementById('modalTitle').innerText.includes('确认回放')");
        await Capture("confirm");
        await Click("dismiss");
        await wait("!document.getElementById('start').disabled && document.getElementById('stop').disabled");
    }
}
