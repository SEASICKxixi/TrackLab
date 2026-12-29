package dev.tracklab.observer;

import android.Manifest;
import android.app.*;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.graphics.*;
import android.graphics.drawable.GradientDrawable;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.net.Uri;
import android.os.*;
import android.util.AtomicFile;
import android.view.*;
import android.widget.*;
import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Locale;
import org.json.JSONObject;

/** An independent GPS observer. Only aggregate measurements are persisted. */
public final class MainActivity extends Activity {
    private static final int NAVY=0xff153346, GREEN=0xff066a5a, PALE=0xffeff6f5;
    private static final int MUTED=0xff466474, LIME=0xff8ee1c4, MINT=0xffdcebe8;
    private static final int PERMISSIONS=1, EXPORT=2;
    private static final String STOP="dev.tracklab.observer.STOP";
    private static final String OPEN="dev.tracklab.observer.OPEN";
    // Session state is confined to the app's main looper. The service holds no Activity reference.
    private static Session session;
    private static AtomicFile report;
    private static long revision;
    private boolean mobile=true, example=true, autoStart, waiting;
    private long rendered=-1;
    private TextView title, status, metres, readouts, metadata, caption, note, preview;
    private boolean showingPreview, resumed;
    private Button single, general, control, export;
    private Plot plot;
    private String exportText;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable tick = new Runnable() {
        @Override public void run() {
            if (rendered != revision || (showingPreview && (!active() ||
                    !session.preview.fresh(SystemClock.elapsedRealtimeNanos())))) render();
            handler.postDelayed(this,400);
        }
    };
    private int dp(int n) { return Math.round(n * getResources().getDisplayMetrics().density); }
    private static String fmt(String format,Object... args) { return String.format(Locale.US,format,args); }
    private static String duration(double s) {
        int sec = (int)Math.round(s);
        return fmt("%02d:%02d",sec/60,sec%60);
    }
    private GradientDrawable box(int color,int radius) {
        GradientDrawable b = new GradientDrawable();
        b.setColor(color); b.setCornerRadius(dp(radius)); return b;
    }
    private TextView label(LinearLayout parent, String msg, int font, int color, int space) {
        TextView v = new TextView(this);
        v.setText(msg); v.setTextColor(color); v.setTextSize(font);
        v.setPadding(0,dp(space),0,0); parent.addView(v); return v;
    }
    private LinearLayout row(LinearLayout parent, int top) {
        LinearLayout row = new LinearLayout(this);
        row.setPadding(0,dp(top),0,0);
        parent.addView(row,new LinearLayout.LayoutParams(-1,-2));
        return row;
    }
    private void tint(Button b,boolean strong) {
        b.setBackground(box(strong?GREEN:MINT,10));
        b.setTextColor(strong?Color.WHITE:GREEN);
    }
    private Button action(LinearLayout row,String text,boolean strong) {
        Button b = new Button(this);
        b.setText(text); b.setTextSize(14); tint(b,strong);
        b.setAllCaps(false); b.setMinHeight(dp(46)); b.setPadding(dp(3),dp(6),dp(3),dp(6));
        LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(0,-2,1);
        lp.setMargins(dp(3),0,dp(3),0); row.addView(b,lp); return b;
    }
    private static void initReport(Context ctx) {
        if (report==null) report=new AtomicFile(new File(ctx.getFilesDir(),"report.json"));
    }
    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        initReport(this);
        boolean restored=state!=null;
        // Legacy host-driven GPS readings are accepted only on the Android emulator.
        boolean emulator="ranchu".equals(Build.HARDWARE) || "goldfish".equals(Build.HARDWARE);
        Intent intent=getIntent();
        boolean fromScript=intent.hasExtra("mobile") || intent.hasExtra("example") || intent.getAction()==null;
        mobile=!emulator || !fromScript || intent.getBooleanExtra("mobile",false);
        example=intent.getBooleanExtra("example",mobile);
        autoStart=emulator&&fromScript&&!restored;
        if(restored) {
            mobile=state.getBoolean("mobile"); example=state.getBoolean("example");
            exportText=state.getString("export");
        }
        if(session==null) session=Session.restore();
        if(!autoStart && session!=null && session.active) {
            mobile=session.mobile; example=session.example;
        }
        getWindow().setDecorFitsSystemWindows(false);
        if(Build.VERSION.SDK_INT>=33) setRecentsScreenshotEnabled(false);
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(PALE);
        LinearLayout screen = new LinearLayout(this);
        screen.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(screen);
        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.VERTICAL); top.setBackgroundColor(NAVY); screen.addView(top);
        title=label(top,"TrackLab    /    定位观察器",17,Color.WHITE,0);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        status=label(top,"",13,LIME,5);
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL); screen.addView(content);
        scroll.setOnApplyWindowInsetsListener((v,i)->{
            Insets pad=i.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
            top.setPadding(dp(19)+pad.left,dp(15)+pad.top,dp(19)+pad.right,dp(16));
            content.setPadding(dp(16)+pad.left,0,dp(16)+pad.right,dp(18)+pad.bottom);
            return WindowInsets.CONSUMED;
        });
        LinearLayout tabs=row(content,14);
        single=action(tabs,"400 米单圈",true);
        general=action(tabs,"自定义路线",false);
        single.setOnClickListener(v->choose(true)); general.setOnClickListener(v->choose(false));
        label(content,"设备实测距离",13,MUTED,14);
        metres=label(content,"0.0 米",34,NAVY,0);
        metres.setTypeface(Typeface.DEFAULT_BOLD);
        readouts=label(content,"",15,GREEN,0);
        preview=label(content,"",13,GREEN,6);
        preview.setSaveEnabled(false);
        plot=new Plot(this); plot.setBackground(box(Color.WHITE,14));
        int chartHeight=Math.min(220,Math.max(142,getResources().getConfiguration().screenHeightDp/4));
        LinearLayout.LayoutParams chart=new LinearLayout.LayoutParams(-1,dp(chartHeight));
        chart.setMargins(0,dp(12),0,dp(3)); content.addView(plot,chart);
        metadata=label(content,"",13,MUTED,6);
        caption=label(content,"",13,MUTED,5);
        LinearLayout actions=row(content,14);
        control=action(actions,"开始观察",true);
        export=action(actions,"导出摘要",false);
        control.setOnClickListener(v->{
            if(active()) {
                stopService(new Intent(this,CaptureService.class));
            } else requestStart();
        });
        export.setOnClickListener(v->saveSummary());
        note=label(content,"",12,MUTED,12);
        setContentView(scroll);
        WindowInsetsController bars=getWindow().getInsetsController();
        if(bars!=null) bars.setSystemBarsAppearance(WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS,
            WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS|WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS);
        render();
    }
    private static boolean active() { return session!=null&&session.active; }
    private void choose(boolean isExample) {
        if(active() || waiting) return;
        example=isExample; render();
    }
    @Override public void onSaveInstanceState(Bundle out) {
        out.putBoolean("mobile",mobile); out.putBoolean("example",example);
        out.putString("export",exportText); super.onSaveInstanceState(out);
    }
    @Override public void onResume() { super.onResume(); resumed=true; render(); handler.post(tick); }
    @Override public void onPause() {
        resumed=false;
        handler.removeCallbacks(tick);
        preview.setText("");
        showingPreview=false;
        super.onPause();
    }
    @Override public void onPostResume() {
        super.onPostResume();
        if(autoStart) { autoStart=false; requestStart(); }
    }
    @Override public void onStop() {
        // Preserve legacy monitoring semantics for the dedicated emulator.
        if(active() && !session.mobile && !isChangingConfigurations()) stopService(new Intent(this,CaptureService.class));
        super.onStop();
    }
    private boolean has(String permission) {
        return checkSelfPermission(permission)==PackageManager.PERMISSION_GRANTED;
    }
    private void requestStart() {
        if(!has(Manifest.permission.ACCESS_FINE_LOCATION)) {
            requestPermissions(new String[]{Manifest.permission.ACCESS_COARSE_LOCATION,Manifest.permission.ACCESS_FINE_LOCATION},PERMISSIONS);
        } else if(Build.VERSION.SDK_INT>=33&&!has(Manifest.permission.POST_NOTIFICATIONS)) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS},PERMISSIONS);
        } else begin();
    }
    @Override public void onRequestPermissionsResult(int request,String[] permissions,int[] granted) {
        super.onRequestPermissionsResult(request,permissions,granted);
        if(request!=PERMISSIONS||permissions.length==0) return;
        if(!has(Manifest.permission.ACCESS_FINE_LOCATION)) {
            status.setText("请在应用权限中允许精确位置，再点开始观察");
        } else if(Manifest.permission.POST_NOTIFICATIONS.equals(permissions[0])) {
            // Without notifications the user can still stop observation in this activity.
            begin();
        } else requestStart();
    }
    private void begin() {
        if(waiting || active()) return;
        waiting=true;
        render();
        try {
            Intent i=new Intent(this,CaptureService.class);
            i.putExtra("example",example).putExtra("mobile",mobile);
            startForegroundService(i);
            handler.postDelayed(()->{ waiting=false; render(); },700);
        } catch(RuntimeException e) {
            waiting=false; render(); status.setText("观察服务未启动，请检查系统权限和定位开关");
        }
    }
    private void render() {
        rendered=revision;
        Session s=session;
        boolean running=active(), locked=running||waiting;
        if(running) { mobile=s.mobile; example=s.example; }
        single.setEnabled(!locked); general.setEnabled(!locked);
        tint(single,example); tint(general,!example);
        single.setSelected(example); general.setSelected(!example);
        control.setEnabled(!waiting);
        boolean hasPreview=mobile && s!=null && s.mobile && s.preview.count>0;
        control.setText(running?"结束观察":waiting?"准备中…":s!=null&&(s.count>0||hasPreview)?"重新观察":"开始观察");
        export.setEnabled(!locked&&s!=null&&s.json!=null);
        export.setAlpha(export.isEnabled()?1f:.53f);
        title.setText("TrackLab    /    "+(mobile?"真机定位观察":example?"示例环线观察":"设备观察器"));
        double distance=s==null?0:s.distance, sec=s==null?0:s.seconds;
        metres.setText(fmt("%.1f 米",distance));
        readouts.setText("用时 "+duration(sec)+"　平均配速 "+(distance>0?duration(1000*sec/distance)+" / 公里":"—"));
        preview.setVisibility(hasPreview?View.VISIBLE:View.GONE);
        showingPreview=false;
        if(hasPreview) {
            PreviewStats p=s.preview;
            String coords=running && resumed?p.coordinates(SystemClock.elapsedRealtimeNanos()):"";
            showingPreview=!coords.isEmpty();
            String details=fmt("静止预览 %d 点　距首点最远 %.2f 米",p.count,p.maxDriftMeters);
            if(p.mixedSessions) details+="\n多次会话，请重新观察";
            else if(p.sessionId==null) details+="\n缺少预览会话编号，无法配对";
            preview.setText(showingPreview?details+"\n"+coords:details);
        } else preview.setText("");
        metadata.setText(fmt("运动点 %d 个　最大间隔 %.2f 秒",s==null?0:s.count,s==null?0:s.largestGap));
        caption.setText("最后速度 "+(s!=null&&s.speed>=0?fmt("%.2f 米/秒",s.speed):"—")+
            "　模拟标记 "+(s==null||s.count==0?"—":s.mockCount==s.count?"全部":s.mockCount>0?"部分":"无"));
        status.setText(waiting&&!running?"正在准备观察…":
                s!=null && s.error!=null?s.error:
                !running?(s!=null&&s.count>0?"上次"+(s.example?"单圈":"自定义")+"结果 · 已停止":hasPreview?"静止预览 · 观察已停止":"选择路线模式，点击开始观察"):
                showingPreview?"收到静止预览 · 不计入运动":
                s.count==0?(example?"等待示例起点":"等待第一个轨迹点")+(mobile?" · 仅接收模拟位置":" · GPS"):
                mobile?"仅接收系统标记的模拟位置":"正在观察 · GPS");
        String guidance=mobile?
            (example?"仅适用于内置 400 米单圈。":"用于自定义、多圈或带停顿的路线。")+
            "开始观察后从回放通知启动。切换应用可继续观察。":
            "模拟器前台测量。切换应用会结束观察。";
        if(Build.VERSION.SDK_INT>=33&&!has(Manifest.permission.POST_NOTIFICATIONS))
            guidance+=" 未授权通知时，请返回此处结束观察。";
        note.setText(guidance+" 重新观察会覆盖上次摘要，摘要不含坐标。");
        plot.invalidate();
    }
    private void saveSummary() {
        if(active() || session==null || session.json==null) return;
        exportText=session.json;
        Intent i=new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("application/json").putExtra(Intent.EXTRA_TITLE,"TrackLab-Observer-"+System.currentTimeMillis()+".json");
        try { startActivityForResult(i,EXPORT); }
        catch(RuntimeException e) { Toast.makeText(this,"找不到系统文件选择器",Toast.LENGTH_LONG).show(); }
    }
    @Override protected void onActivityResult(int request,int result,Intent data) {
        super.onActivityResult(request,result,data);
        if(request!=EXPORT) return;
        Uri destination=data==null?null:data.getData();
        if(result!=RESULT_OK||destination==null||exportText==null) return;
        try(OutputStream stream=getContentResolver().openOutputStream(destination,"wt")) {
            stream.write(exportText.getBytes(StandardCharsets.UTF_8));
            Toast.makeText(this,"摘要已导出",Toast.LENGTH_SHORT).show();
        } catch(Exception e) { Toast.makeText(this,"无法保存文件，请更换导出位置",Toast.LENGTH_LONG).show(); }
        exportText=null;
    }

    /** The service is entered from a visible Activity only, with a user-visible stop action. */
    public static final class CaptureService extends Service implements LocationListener {
        private LocationManager manager;
        private Session owned;
        private static final int ID=12;
        private static final String CHANNEL="tracklab.measurement";
        @Override public IBinder onBind(Intent i){ return null; }
        @Override public int onStartCommand(Intent intent,int flags,int id) {
            if(intent==null || STOP.equals(intent.getAction())) {
                stopSelf(); return START_NOT_STICKY;
            }
            if(owned!=null && owned.active) return START_NOT_STICKY;
            initReport(this);
            owned=new Session(intent.getBooleanExtra("mobile",true),intent.getBooleanExtra("example",true));
            manager=getSystemService(LocationManager.class);
            session=owned;
            try {
                startForeground(ID,notice(),ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION);
                if(!manager.isLocationEnabled() || !manager.isProviderEnabled(LocationManager.GPS_PROVIDER)) {
                    owned.error="请开启系统定位后重新观察"; stopSelf(); return START_NOT_STICKY;
                }
                owned.active=true;
                owned.notBefore=SystemClock.elapsedRealtimeNanos();
                manager.requestLocationUpdates(LocationManager.GPS_PROVIDER,0,0f,this,Looper.getMainLooper());
                owned.save();
            } catch(RuntimeException e) {
                owned.error="定位不可用，请检查系统定位和精确位置权限";
                stopSelf();
            }
            return START_NOT_STICKY;
        }
        private Notification notice() {
            NotificationManager nm=getSystemService(NotificationManager.class);
            nm.createNotificationChannel(new NotificationChannel(CHANNEL,"独立定位观察",NotificationManager.IMPORTANCE_LOW));
            Intent view=new Intent(this,MainActivity.class).setAction(OPEN)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP|Intent.FLAG_ACTIVITY_CLEAR_TOP);
            Intent end=new Intent(this,CaptureService.class).setAction(STOP);
            PendingIntent open=PendingIntent.getActivity(this,0,view,PendingIntent.FLAG_IMMUTABLE);
            PendingIntent stop=PendingIntent.getService(this,1,end,PendingIntent.FLAG_IMMUTABLE);
            return new Notification.Builder(this,CHANNEL)
                .setSmallIcon(android.R.drawable.ic_menu_mylocation)
                .setContentTitle("TrackLab 观察器 · "+(owned.example?"400 米单圈":"自定义路线"))
                .setContentText(owned.mobile?"独立测量中，仅记录模拟位置":"模拟器 GPS 观察中")
                .setContentIntent(open).setOngoing(true).setOnlyAlertOnce(true)
                .setCategory(Notification.CATEGORY_SERVICE)
                .addAction(new Notification.Action.Builder(android.R.drawable.ic_media_pause,"结束观察",stop).build())
                .build();
        }
        @Override public void onLocationChanged(Location point) {
            if(owned==null||!owned.active) return;
            // Never use a real coordinate as a route point in phone mode, including
            // the real GPS reading that may immediately follow provider removal.
            boolean mock=Build.VERSION.SDK_INT>=31?point.isMock():point.isFromMockProvider();
            if(owned.mobile) {
                if(!mock) {
                    if(owned.preview.fresh(SystemClock.elapsedRealtimeNanos())) revision++;
                    owned.preview.hide();
                    return;
                }
                Bundle extra=point.getExtras();
                if(extra!=null && extra.getBoolean("tracklabPreview",false)) {
                    if(LocationManager.GPS_PROVIDER.equals(point.getProvider()) &&
                        owned.preview.record(extra.getString("tracklabSessionId"),owned.notBefore,
                            point.getElapsedRealtimeNanos(),point.getTime(),point.getLatitude(),point.getLongitude())) {
                        owned.save();
                    }
                    return;
                }
            }
            owned.record(point,mock);
        }
        @Override public void onProviderDisabled(String provider) {
            if(owned!=null && !manager.isLocationEnabled()) {
                owned.error="定位已关闭，请开启后重试"; stopSelf();
            }
        }
        @Override public void onDestroy() {
            if(manager!=null) {
                try { manager.removeUpdates(this); } catch(SecurityException ignore) {}
            }
            if(owned!=null) { owned.active=false; owned.preview.finish(); owned.save(); }
            stopForeground(STOP_FOREGROUND_REMOVE);
            super.onDestroy();
        }
    }

    private static final class Session {
        final boolean mobile,example;
        final ArrayList<Location> path=new ArrayList<>();
        final PreviewStats preview=new PreviewStats();
        int count,ignored,repeats,mockCount;
        double distance,seconds,largestGap,speed=-1;
        boolean sampleInside=true,active;
        long started,lastTime,notBefore,firstFixAtMillis,lastFixAtMillis;
        String sessionId;
        boolean mixedSessions;
        String json,error;
        Session(boolean mobile,boolean example) { this.mobile=mobile; this.example=example; }
        static Session restore() {
            if(!report.getBaseFile().exists()) return null;
            try {
                JSONObject o=new JSONObject(new String(report.readFully(),StandardCharsets.UTF_8));
                Session s=new Session(o.optBoolean("mobileMode",false),o.optBoolean("exampleMode",false));
                s.count=o.getInt("pointCount"); s.mockCount=o.optInt("mockPointCount",0);
                s.distance=o.getDouble("distanceMeters"); s.seconds=o.getDouble("elapsedSeconds");
                s.largestGap=o.getDouble("maxGapSeconds"); s.speed=o.optDouble("lastSpeedMps",-1);
                s.ignored=o.optInt("ignoredBeforeStart",0); s.repeats=o.optInt("repeatedPoints",0);
                s.sampleInside=o.optBoolean("allInsideExample",false);
                if(s.mobile) {
                    PreviewStats p=s.preview;
                    p.count=o.optInt("previewPointCount",0);
                    p.sessionId=o.isNull("previewSessionId")?null:o.optString("previewSessionId",null);
                    p.maxDriftMeters=o.optDouble("previewMaxDriftMeters",0);
                    p.mixedSessions=o.optBoolean("previewMixedSessions",false);
                    p.lastFixAtMillis=o.optLong("previewLastFixAtMillis",0);
                }
                if(o.optBoolean("active",false)) {
                    s.error="上次观察中断 · 已恢复部分摘要";
                    o.put("active",false); o.put("interrupted",true); o.put("error",s.error);
                    s.persist(o.toString());
                } else { s.json=o.toString(); s.error=o.optString("error",null); }
                return s;
            } catch(Exception e) { return null; }
        }
        private static boolean nearStart(Location p) {
            return Math.hypot(p.getLongitude()*111195.0802335329,
                    p.getLatitude()*111195.0802335329-36.93)<=5;
        }
        void record(Location point,boolean mock) {
            long t=point.getElapsedRealtimeNanos();
            if(t<notBefore||t<=lastTime||!Double.isFinite(point.getLatitude())||
                !Double.isFinite(point.getLongitude())) return;
            if(count==0) {
                if(example&&!nearStart(point)) { ignored++; save(); return; }
                started=t;
            } else {
                Location prev=path.get(path.size()-1);
                if(example && point.getLongitude()==prev.getLongitude() &&
                  point.getLatitude()==prev.getLatitude() &&
                  (count==1 || distance>370 && nearStart(point))) {
                    if(count==1) started=lastTime=t;
                    repeats++; save(); return;
                }
                distance+=prev.distanceTo(point);
                largestGap=Math.max(largestGap,(t-lastTime)/1e9);
            }
            if(mobile) {
                preview.hide();
                Bundle extras=point.getExtras();
                String id=extras==null?null:extras.getString("tracklabSessionId");
                if(id!=null && !id.matches("[0-9a-fA-F-]{36}")) id=null;
                if(count==0) {
                    sessionId=id;
                    firstFixAtMillis=point.getTime();
                } else if(!java.util.Objects.equals(sessionId,id)) mixedSessions=true;
                lastFixAtMillis=point.getTime();
            }
            lastTime=t; seconds=(t-started)/1e9;
            sampleInside &= inFixture(point);
            count++;
            if(mock) mockCount++;
            speed=point.hasSpeed()&&Float.isFinite(point.getSpeed())?point.getSpeed():-1;
            if(path.size()>=4096) {
                for(int i=0;i<2048;i++) path.set(i,path.get(i*2));
                path.subList(2048,path.size()).clear();
            }
            path.add(new Location(point)); save();
        }
        private void persist(String text) {
            json=text;
            FileOutputStream dest=null;
            try {
                dest=report.startWrite();
                dest.write(text.getBytes(StandardCharsets.UTF_8)); report.finishWrite(dest);
            } catch(Exception e) {
                if(dest!=null) report.failWrite(dest);
                error="本地报告写入失败，可结束观察后手动导出";
            }
        }
        void save() {
            try {
                JSONObject o=new JSONObject();
                o.put("version",1); o.put("active",active); o.put("pointCount",count);
                o.put("exampleMode",example); o.put("ignoredBeforeStart",ignored);
                o.put("repeatedPoints",repeats);
                o.put("distanceMeters",distance); o.put("elapsedSeconds",seconds);
                o.put("paceSecondsPerKm",distance>0 ? seconds*1000/distance : JSONObject.NULL);
                o.put("maxGapSeconds",largestGap);
                o.put("allInsideExample",count>0 && example ? sampleInside : JSONObject.NULL);
                o.put("lastSpeedMps",speed>=0 ? speed : JSONObject.NULL);
                o.put("mobileMode",mobile); o.put("mockPointCount",mockCount);
                if(mobile) {
                    o.put("sessionId",sessionId==null?JSONObject.NULL:sessionId);
                    o.put("mixedSessions",mixedSessions);
                    o.put("firstFixAtMillis",firstFixAtMillis);
                    o.put("lastFixAtMillis",lastFixAtMillis);
                    if(count>0) preview.checkPlayback(sessionId,mixedSessions);
                    o.put("previewSessionId",preview.sessionId==null?JSONObject.NULL:preview.sessionId);
                    o.put("previewPointCount",preview.count);
                    o.put("previewMaxDriftMeters",preview.maxDriftMeters);
                    o.put("previewMixedSessions",preview.mixedSessions);
                    o.put("previewLastFixAtMillis",preview.lastFixAtMillis);
                }
                o.put("allMock",count>0 ? mockCount==count : JSONObject.NULL);
                o.put("androidApi",Build.VERSION.SDK_INT); o.put("androidVersion",Build.VERSION.RELEASE);
                o.put("deviceModel",Build.MODEL); o.put("error",error);
                persist(o.toString());
            } catch(Exception e) { error="摘要包含无效的实测值"; }
            revision++;
        }
    }

    private static boolean inFixture(Location fix) {
        // Convex bounds of the synthetic TrackLab 400 m fixture. Only the aggregate is persisted.
        double x=fix.getLongitude()*111195.0802335329, y=fix.getLatitude()*111195.0802335329;
        int[] a={-95,-75,74,96,96,72,-75,-95}, b={36,52,52,32,-32,-52,-52,-32};
        for(int i=0;i<8;i++){
            int j=(i+1)%8;
            if((a[j]-a[i])*(y-b[i])-(b[j]-b[i])*(x-a[i])>0.0001) return false;
        }
        return true;
    }
    private final class Plot extends View {
        final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG);
        Plot(Context c){ super(c); }
        @Override protected void onDraw(Canvas c) {
            float w=getWidth(),h=getHeight(),inset=dp(24);
            paint.setStyle(Paint.Style.STROKE); paint.setStrokeWidth(1); paint.setColor(0xffedf1f2);
            for(float x=dp(26);x<w;x+=dp(26))c.drawLine(x,0,x,h,paint);
            for(float y=dp(26);y<h;y+=dp(26))c.drawLine(0,y,w,y,paint);
            if(session==null||session.path.isEmpty()) {
                paint.setStyle(Paint.Style.FILL);paint.setColor(MUTED);paint.setTextAlign(Paint.Align.CENTER);
                paint.setTextSize(dp(14));c.drawText("等待实测轨迹",w/2,h/2,paint);return;
            }
            ArrayList<Location> path=session.path;
            double scale=Math.max(.001,Math.cos(Math.toRadians(path.get(0).getLatitude())));
            double l=Double.MAX_VALUE,t=l,r=-l,b=-l;
            for(Location p:path) {
                double x=p.getLongitude()*scale,y=-p.getLatitude();
                l=Math.min(l,x);r=Math.max(r,x);t=Math.min(t,y);b=Math.max(b,y);
            }
            double k=Math.min((w-2*inset)/Math.max(.0001,r-l),(h-2*inset)/Math.max(.0001,b-t));
            Path line=new Path();
            float x=0,y=0,sx=0,sy=0;
            for(int i=0;i<path.size();i++) {
                Location p=path.get(i);
                x=(float)(w*.5+(p.getLongitude()*scale-(l+r)*.5)*k);
                y=(float)(h*.5+(-p.getLatitude()-(t+b)*.5)*k);
                if(i==0){sx=x;sy=y;line.moveTo(x,y);} else line.lineTo(x,y);
            }
            paint.setStrokeJoin(Paint.Join.ROUND);paint.setStrokeWidth(dp(3));
            paint.setColor(GREEN);c.drawPath(line,paint);
            paint.setStyle(Paint.Style.FILL);paint.setColor(NAVY);c.drawCircle(sx,sy,dp(7),paint);
            paint.setColor(0xffed8e4d);c.drawCircle(x,y,dp(5),paint);
        }
    }
}
