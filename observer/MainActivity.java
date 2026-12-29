package dev.tracklab.observer;

import android.Manifest;
import android.app.Activity;
import android.content.Context;
import android.content.pm.PackageManager;
import android.graphics.*;
import android.graphics.drawable.GradientDrawable;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.os.Bundle;
import android.os.SystemClock;
import android.util.AtomicFile;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.*;
import java.io.File;
import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.Locale;
import org.json.JSONObject;

/** Foreground-only test instrument. No network permission or access to other applications. */
public final class MainActivity extends Activity implements LocationListener {
    private static final int NAVY = 0xff153346, GREEN = 0xff066a5a, PALE = 0xffeff6f5;
    private static final int MUTED = 0xff466474, LIME = 0xff8ee1c4;
    private final ArrayList<Location> path = new ArrayList<>();
    private LocationManager manager;
    private long started, lastTime;
    private double distance, seconds, largestGap;
    private boolean active, visible, sampleInside, example;
    private int count, ignored, repeats;
    private TextView status, metres, readouts, metadata, caption;
    private Button control;
    private Plot plot;
    private AtomicFile report;
    private String savedError;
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
    private Button action(LinearLayout row,String text,int bg,int fg) {
        Button b = new Button(this);
        b.setText(text); b.setTextSize(15); b.setBackground(box(bg,10)); b.setTextColor(fg);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0,dp(48),1);
        lp.setMargins(dp(3),0,dp(3),0); row.addView(b,lp); return b;
    }
    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().setStatusBarColor(NAVY);
        getWindow().setNavigationBarColor(NAVY);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        manager = (LocationManager)getSystemService(Context.LOCATION_SERVICE);
        example = getIntent().getBooleanExtra("example",false);
        report = new AtomicFile(new File(getFilesDir(),"report.json"));
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(PALE);
        LinearLayout screen = new LinearLayout(this);
        screen.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(screen);
        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.VERTICAL);
        top.setBackgroundColor(NAVY);
        top.setPadding(dp(20),dp(18),dp(20),dp(18));
        screen.addView(top);
        label(top,example?"TrackLab    /    示例环线观察":"TrackLab    /    设备观察器",16,Color.WHITE,0).setTypeface(Typeface.DEFAULT_BOLD);
        status=label(top,"等待 GPS 位置",13,LIME,7);
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(18),dp(14),dp(18),dp(18));
        screen.addView(content);
        label(content,"设备实测距离",13,MUTED,0);
        metres=label(content,"0.0 米",35,NAVY,0);
        metres.setTypeface(Typeface.DEFAULT_BOLD);
        readouts=label(content,"用时 00:00　平均配速 —",15,GREEN,0);
        plot=new Plot(this); plot.setBackground(box(Color.WHITE,14));
        LinearLayout.LayoutParams chart=new LinearLayout.LayoutParams(-1,dp(198));
        chart.setMargins(0,dp(14),0,dp(4));
        content.addView(plot,chart);
        metadata=label(content,"",13,MUTED,6);
        caption=label(content,"",13,MUTED,6);
        LinearLayout row=new LinearLayout(this); row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(0,dp(16),0,dp(8)); content.addView(row);
        control=action(row,"结束观察",GREEN,Color.WHITE);
        Button reset=action(row,"重置并等待",0xffdcebe8,GREEN);
        control.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { if(active) finishObservation(); else requestStart(); }
        });
        reset.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { requestStart(); }
        });
        label(content,"前台测试专用。轨迹仅在内存中显示，摘要保存到应用私有目录。切换应用将结束观察。",12,MUTED,0);
        setContentView(scroll);
        requestStart();
    }
    @Override public void onStart() { super.onStart(); visible=true; if(active) listen(); }
    @Override public void onStop() {
        if(active) finishObservation();
        visible=false; super.onStop();
    }
    private void requestStart() {
        if(checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)!=PackageManager.PERMISSION_GRANTED) {
            status.setText("请授予精确位置权限"); control.setText("申请权限");
            requestPermissions(new String[]{Manifest.permission.ACCESS_COARSE_LOCATION,Manifest.permission.ACCESS_FINE_LOCATION},1);
        } else reset();
    }
    @Override public void onRequestPermissionsResult(int request,String[] perms,int[] granted) {
        super.onRequestPermissionsResult(request,perms,granted);
        if(checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)==PackageManager.PERMISSION_GRANTED) reset();
    }
    private void reset() {
        manager.removeUpdates(this);
        path.clear(); distance=0; seconds=0; count=ignored=repeats=0; largestGap=0;
        started=lastTime=0; savedError=null;
        sampleInside=true; active=true;
        if(visible) listen();
        update();
    }
    private long notBefore;
    private void listen() {
        notBefore=SystemClock.elapsedRealtimeNanos();
        try {
            if(!manager.isProviderEnabled(LocationManager.GPS_PROVIDER)) {
                active=false; savedError="请开启定位后重置";
            } else manager.requestLocationUpdates(LocationManager.GPS_PROVIDER,0,0f,this);
        } catch (SecurityException | IllegalArgumentException ex) {
            active=false; savedError="定位不可用，请核实权限或设备配置";
        }
        update();
    }
    private void finishObservation() {
        manager.removeUpdates(this); active=false; update();
    }
    @Override public void onProviderDisabled(String provider) { savedError="定位已关闭，请开启后重置"; finishObservation(); }
    @Override public void onProviderEnabled(String provider) { }
    @Override public void onStatusChanged(String provider,int code,Bundle extras) { }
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
    @Override public void onLocationChanged(Location point) {
        long time=point.getElapsedRealtimeNanos();
        if(!active||time<notBefore||time<=lastTime) return;
        if(count==0) {
            // API 30 also delivers the emulator's old position once per second.
            // This gate is opt-in, applies before the sample track starts only,
            // and accepts the actual GPS reading rather than snapping it.
            if (example && Math.hypot(point.getLongitude()*111195.0802335329,
                    point.getLatitude()*111195.0802335329-36.93)>5) {
                ignored++;
                update();
                return;
            }
            started=time;
        }
        else {
            Location prev=path.get(path.size()-1);
            float movement=prev.distanceTo(point);
            if (example && point.getLongitude()==prev.getLongitude() &&
                    point.getLatitude()==prev.getLatitude() &&
                    (count==1 || distance>370 && Math.hypot(point.getLongitude()*111195.0802335329,
                        point.getLatitude()*111195.0802335329-36.93)<5)) {
                // Exclude waiting at either end of the fixture. Time between
                // two distinct fixes during the lap still includes any pause.
                if(count==1) started=lastTime=time;
                repeats++;
                update();
                return;
            }
            distance+=movement;
            largestGap=Math.max(largestGap,(time-lastTime)/1e9);
        }
        lastTime=time; seconds=(time-started)/1e9;
        sampleInside &= inFixture(point);
        count++;
        // Downsample only the drawing buffer. Measurements still use every consecutive fix.
        if(path.size()>=4096) {
            for(int i=0;i<2048;i++) path.set(i,path.get(i*2));
            path.subList(2048,path.size()).clear();
        }
        path.add(new Location(point)); update();
    }
    private void update() {
        Location last=path.isEmpty()?null:path.get(path.size()-1);
        double pace=distance>0 ? seconds*1000/distance : 0;
        FileOutputStream dest=null;
        try {
            JSONObject o=new JSONObject();
            o.put("version",1); o.put("active",active); o.put("pointCount",count);
            o.put("exampleMode",example); o.put("ignoredBeforeStart",ignored);
            o.put("repeatedPoints",repeats);
            o.put("distanceMeters",distance); o.put("elapsedSeconds",seconds);
            o.put("paceSecondsPerKm",distance>0 ? pace : JSONObject.NULL);
            o.put("maxGapSeconds",largestGap);
            o.put("allInsideExample",count>0 ? sampleInside : JSONObject.NULL);
            o.put("lastSpeedMps",last!=null&&last.hasSpeed()?last.getSpeed():JSONObject.NULL);
            dest=report.startWrite();dest.write(o.toString().getBytes("UTF-8"));
            report.finishWrite(dest);
        } catch(Exception e) {
            if(dest!=null) report.failWrite(dest);
            savedError="无法保存本机报告";
        }
        control.setText(active?"结束观察":"重新观察");
        metres.setText(fmt("%.1f 米",distance));
        readouts.setText("用时 "+duration(seconds)+"　平均配速 "+(pace>0?duration(pace)+" / 公里":"—"));
        metadata.setText(fmt("已接收 %d 个点　最大间隔 %.2f 秒",count, largestGap));
        caption.setText("最后速度　"+(last!=null&&last.hasSpeed()?fmt("%.2f 米/秒",last.getSpeed()):"—"));
        status.setText(savedError!=null?savedError:!active?"已停止 · 报告已保存":
            count==0?(example?"等待示例起点 · 已略过 "+ignored+" 点":"等待新的 GPS 位置"):
            example?"已忽略 "+repeats+" 个静止重复点":"正在观察 · GPS");
        plot.invalidate();
    }
    private final class Plot extends View {
        final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG);
        Plot(Context c){ super(c); }
        @Override protected void onDraw(Canvas c) {
            float w=getWidth(),h=getHeight(),inset=dp(24);
            paint.setStyle(Paint.Style.STROKE); paint.setStrokeWidth(1); paint.setColor(0xffedf1f2);
            for(float x=dp(26);x<w;x+=dp(26))c.drawLine(x,0,x,h,paint);
            for(float y=dp(26);y<h;y+=dp(26))c.drawLine(0,y,w,y,paint);
            if(path.isEmpty()) {
                paint.setStyle(Paint.Style.FILL);paint.setColor(MUTED);paint.setTextAlign(Paint.Align.CENTER);
                paint.setTextSize(dp(14));c.drawText("等待实测轨迹",w/2,h/2,paint);return;
            }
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
