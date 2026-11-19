package dev.ryadom.app;

import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.util.SizeF;
import android.view.Gravity;
import android.view.View;
import android.widget.RemoteViews;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public class TodayWidget extends AppWidgetProvider {
    enum Kind { TODAY, NEXT, CHECKLIST, QUICK, PHOTO, GROUP }

    public static final class Next extends TodayWidget {}
    public static final class Checklist extends TodayWidget {}
    public static final class Quick extends TodayWidget {}
    public static final class Photo extends TodayWidget {}
    public static final class Group extends TodayWidget {}

    private static final List<Class<? extends TodayWidget>> PROVIDERS = java.util.Arrays.asList(
            TodayWidget.class, Next.class, Checklist.class, Quick.class, Photo.class, Group.class);

    static Kind kind(AppWidgetManager manager, int id) {
        var info = manager.getAppWidgetInfo(id);
        if (info == null) return Kind.TODAY;
        for (int i = 0; i < PROVIDERS.size(); i++) {
            if (PROVIDERS.get(i).getName().equals(info.provider.getClassName())) return Kind.values()[i];
        }
        return Kind.TODAY;
    }

    static int[] ids(Context context, Kind kind) {
        return AppWidgetManager.getInstance(context).getAppWidgetIds(
                new ComponentName(context, PROVIDERS.get(kind.ordinal())));
    }

    static void updateAll(Context context) {
        for (Kind kind : Kind.values()) for (int id : ids(context, kind)) update(context, id);
    }

    @Override public void onReceive(Context context,Intent intent){
        if("dev.ryadom.app.WIDGET_CHECK".equals(intent.getAction()))WidgetData.enqueueToggle(context,intent);
        else super.onReceive(context,intent);
    }

    @Override public void onUpdate(Context context, AppWidgetManager manager, int[] ids) {
        for (int id : ids) update(context, id);
        RoomSync.enqueue(context);
    }

    @Override public void onAppWidgetOptionsChanged(Context context, AppWidgetManager manager, int id, Bundle options) {
        update(context, id);
    }

    @Override public void onDeleted(Context context, int[] ids) {
        for (int id : ids) WidgetData.erase(context, id);
    }

    static void update(Context context, int id) {
        AppWidgetManager manager = AppWidgetManager.getInstance(context);
        Bundle options = manager.getAppWidgetOptions(id);
        Kind kind = kind(manager, id);
        Design design = new Design(context, AlarmReceiver.preferences(context));
        JSONObject data = WidgetData.cached(context, id);
        if (Build.VERSION.SDK_INT >= 31) {
            java.util.ArrayList<SizeF> sizes = options.getParcelableArrayList(AppWidgetManager.OPTION_APPWIDGET_SIZES);
            if (sizes != null && !sizes.isEmpty()) {
                Map<SizeF, RemoteViews> layouts = new LinkedHashMap<>();
                for (SizeF size : sizes) {
                    if (layouts.size() >= 4) break;
                    layouts.put(size, layout(context, id, kind, design, data, (int)size.getWidth(), (int)size.getHeight()));
                }
                manager.updateAppWidget(id, new RemoteViews(layouts));
                return;
            }
        }
        int minWidth = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 160);
        int minHeight = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 90);
        int maxWidth = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH, minWidth);
        int maxHeight = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, minHeight);
        manager.updateAppWidget(id, maxWidth != minWidth || maxHeight != minHeight
                ? new RemoteViews(layout(context,id,kind,design,data,maxWidth,minHeight),
                                  layout(context,id,kind,design,data,minWidth,maxHeight))
                : layout(context,id,kind,design,data,minWidth,minHeight));
    }

    private static RemoteViews layout(Context ctx,int id,Kind kind,Design d,JSONObject data,int width,int height) {
        RemoteViews card = view(ctx, R.layout.today_widget);
        int body = R.id.widget_body;
        boolean compact = height < 81;
        int inset = dp(ctx, compact ? 6 : width < 140 ? 9 : 12);
        card.setViewPadding(body, inset, inset, inset, inset);
        card.setImageViewBitmap(R.id.widget_bg, background(d,width,height));
        PendingIntent notes = open(ctx,id,"notes",null,null,false);
        PendingIntent alarms = open(ctx,id,"alarms",null,null,false);

        switch(kind) {
            case NEXT:
                addAlarm(ctx,card,body,d,width,height,alarms);
                break;
            case TODAY:
                RemoteViews row = view(ctx,R.layout.widget_row);
                boolean side = width >= 215;
                RemoteViews alarmColumn = side ? view(ctx,R.layout.widget_column) : card;
                addAlarm(ctx,alarmColumn,side ? R.id.widget_column : body,d,side ? width/2 : width,
                         side ? height : height < 136 ? 68 : height/2,alarms);
                String pinned = AlarmReceiver.preferences(ctx).getString("widget_note", "");
                if(side || height >= 110) {
                    RemoteViews column = side ? view(ctx,R.layout.widget_column) : card;
                    int target=side ? R.id.widget_column : body;
                    if(!compact)text(ctx,column,target,"ЗАМЕТКИ",11,d.muted,1,notes);
                    text(ctx,column,target,pinned.isEmpty()?"Открыть заметки":pinned,side?16:14,d.text,Math.max(1,Math.min(4,(height-35)/21)),notes);
                    if(side){row.addView(R.id.widget_row,alarmColumn);row.addView(R.id.widget_row,column);card.addView(body,row);}
                }
                break;
            case QUICK:
                String folder = WidgetData.target(ctx,id);
                if (!compact) text(ctx,card,body,"БЫСТРАЯ ЗАМЕТКА",11,d.muted,1,notes);
                RemoteViews buttons = width >= 94 ? view(ctx,R.layout.widget_row) : card;
                for(int i=0;i<2;i++){
                    RemoteViews col = width >= 94 ? view(ctx,R.layout.widget_column) : card;
                    text(ctx,col,width >= 94 ? R.id.widget_column : body,i==0?"＋ Текст":"＋ Фото",
                        compact?12:17,d.accent,1,open(ctx,id,"notes","new",folder,i==1));
                    if(width>=94)buttons.addView(R.id.widget_row,col);
                }
                if(width>=94)card.addView(body,buttons);
                break;
            case CHECKLIST:
                String label=data.optString("label","Список из папки");
                PendingIntent folderOpen = open(ctx,id,"notes","folder",WidgetData.target(ctx,id),false);
                if(!compact)text(ctx,card,body,label,13,d.accent,1,folderOpen);
                JSONArray items=data.optJSONArray("items");
                int rows=Math.max(1,Math.min(12,(height-(compact?10:43))/27));
                if(items==null||items.length()==0) {
                    text(ctx,card,body,"Нет пунктов списка",15,d.text,2,folderOpen);
                }else{
                    for(int i=0;i<Math.min(rows,items.length());i++){
                        JSONObject item=items.optJSONObject(i);
                        boolean done=item.optBoolean("done");
                        text(ctx,card,body,(done?"✓  ":"○  ")+item.optString("text"),15,done?d.muted:d.text,1,
                             WidgetData.toggleIntent(ctx,id,item));
                    }
                }
                break;
            case PHOTO:
                PendingIntent photoOpen=open(ctx,id,"notes","photo",WidgetData.target(ctx,id),false);
                Bitmap photo=NotePhoto.decode(data.optString("image"), width<200 ? 140:180);
                if(photo!=null){
                    RemoteViews image=view(ctx,R.layout.widget_image);
                    image.setImageViewBitmap(R.id.widget_image,photo);
                    image.setOnClickPendingIntent(R.id.widget_image,photoOpen);card.addView(body,image);
                }
                text(ctx,card,body,data.optString("title","Фото группы"),15,d.text, compact?1:2,photoOpen);
                if(!compact && photo!=null)text(ctx,card,body,data.optString("author",""),11,d.muted,1,photoOpen);
                break;
            case GROUP:
                if(!compact)text(ctx,card,body,data.optString("label","БУДИЛЬНИКИ ГРУППЫ"),12,d.accent,1,alarms);
                JSONArray list=data.optJSONArray("alarms");
                int available=Math.max(1,Math.min(10,(height-(compact?12:40))/26));
                boolean added=false;
                if(list!=null)for(int i=0;i<list.length() && available>0;i++){
                    JSONObject item=list.optJSONObject(i);
                    long time=item.optLong("time");
                    if(time<=System.currentTimeMillis())continue;
                    text(ctx,card,body,Design.formatTime(time)+"  ·  "+item.optString("name")+
                            (width>=220?"  ·  "+item.optString("title"):""),15,d.text,1,alarms);
                    available--;added=true;
                }
                if(!added)text(ctx,card,body,"Нет ближайших сигналов",15,d.text,2,alarms);
                break;
        }
        return card;
    }

    private static void addAlarm(Context ctx,RemoteViews dest,int parent,Design design,int width,int height,PendingIntent open){
        LocalAlarms.Entry next=LocalAlarms.nextShared(ctx,System.currentTimeMillis());
        if(height>=108)text(ctx,dest,parent,"БЛИЖАЙШИЙ БУДИЛЬНИК",10,design.muted,1,open);
        text(ctx,dest,parent,next==null?"Нет будильника":Design.formatTime(next.time()),
                next==null?17:Math.min(62,Math.max(24,Math.min(width/3,height/2))),design.text,1,open);
        if(next!=null&&height>=82){
            text(ctx,dest,parent,next.schedule().title(),14,design.muted,height>=150?2:1,open);
            if(height>=144)text(ctx,dest,parent,new java.text.SimpleDateFormat("d MMM",new java.util.Locale("ru","RU"))
                    .format(new java.util.Date(next.time())),12,design.muted,1,open);
        }
    }

    private static void text(Context ctx,RemoteViews into,int parent,String label,int sp,int color,int lines,PendingIntent click){
        RemoteViews item=view(ctx,R.layout.widget_text);
        item.setTextViewText(R.id.widget_text,label);
        item.setTextColor(R.id.widget_text,color);
        item.setTextViewTextSize(R.id.widget_text,android.util.TypedValue.COMPLEX_UNIT_SP,sp);
        item.setInt(R.id.widget_text,"setMaxLines",lines);
        item.setOnClickPendingIntent(R.id.widget_text,click);
        into.addView(parent,item);
    }

    private static RemoteViews view(Context ctx,int layout){return new RemoteViews(ctx.getPackageName(),layout);}
    private static int dp(Context ctx,int n){return Math.round(n*ctx.getResources().getDisplayMetrics().density);}

    private static Bitmap background(Design design,int width,int height){
        int w=Math.max(1,Math.min(170,width/2)),h=Math.max(1,Math.min(170,height/2));
        float radius=design.radius/2f;
        Bitmap art=Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888);
        var paint=new Paint(Paint.ANTI_ALIAS_FLAG);
        paint.setColor(design.surface);
        var canvas=new Canvas(art);
        canvas.drawRoundRect(0,0,w,h,radius,radius,paint);
        paint.setStyle(Paint.Style.STROKE);paint.setColor(design.line);
        canvas.drawRoundRect(.5f,.5f,w-.5f,h-.5f,radius,radius,paint);
        return art;
    }

    private static PendingIntent open(Context ctx,int id,String screen,String action,String target,boolean photo){
        Intent intent=new Intent(ctx,MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .setData(Uri.parse("ryadom://widget/"+id+"/"+screen+"/"+action+"/"+photo))
                .putExtra("screen",screen).putExtra("widget_action",action).putExtra("widget_target",target)
                .putExtra("widget_room",WidgetData.room(ctx,id)).putExtra("widget_photo",photo);
        return PendingIntent.getActivity(ctx,0,intent,PendingIntent.FLAG_UPDATE_CURRENT|PendingIntent.FLAG_IMMUTABLE);
    }
}
