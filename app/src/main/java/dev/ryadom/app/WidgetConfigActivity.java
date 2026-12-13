package dev.ryadom.app;

import android.app.Activity;
import android.appwidget.AppWidgetManager;
import android.content.Intent;
import android.os.Bundle;
import android.widget.ImageButton;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import com.google.android.gms.tasks.Tasks;
import com.google.firebase.auth.FirebaseAuth;
import com.google.firebase.firestore.DocumentReference;
import com.google.firebase.firestore.FirebaseFirestore;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

public final class WidgetConfigActivity extends Activity {
    private int widget;
    private String room;
    private Design design;
    private LinearLayout rows;

    @Override public void onCreate(Bundle state){
        super.onCreate(state);
        setResult(RESULT_CANCELED);
        var manager=AppWidgetManager.getInstance(this);
        widget=getIntent().getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID,AppWidgetManager.INVALID_APPWIDGET_ID);
        var info=manager.getAppWidgetInfo(widget);
        if(info==null || !getPackageName().equals(info.provider.getPackageName())){finish();return;}
        TodayWidget.Kind kind=TodayWidget.kind(manager,widget);
        design=new Design(this,AlarmReceiver.preferences(this));
        room=AlarmReceiver.preferences(this).getString("room","");
        ScrollView scroll=new ScrollView(this);
        rows=new LinearLayout(this);rows.setOrientation(LinearLayout.VERTICAL);
        int padding=dp(20);rows.setPadding(padding,padding,padding,padding);rows.setBackgroundColor(design.background);
        scroll.setBackgroundColor(design.background);scroll.addView(rows);
        design.applyInsets(getWindow(), scroll);
        setContentView(scroll);
        getWindow().setStatusBarColor(design.background);getWindow().setNavigationBarColor(design.background);
        TextView heading=new TextView(this);
        heading.setText(kind==TodayWidget.Kind.PHOTO?"Выберите заметку с фото":
            kind==TodayWidget.Kind.GROUP?"Чьи будильники показать":"Выберите папку");
        heading.setTextColor(design.text);heading.setTextSize(22);heading.setTypeface(design.title);
        LinearLayout bar = new LinearLayout(this);
        bar.setGravity(android.view.Gravity.CENTER_VERTICAL);
        bar.addView(heading, new LinearLayout.LayoutParams(0, -2, 1));
        ImageButton close = new ImageButton(this);
        close.setImageResource(R.drawable.ic_close);
        close.setColorFilter(design.text);
        close.setContentDescription("Закрыть");
        var background = new android.graphics.drawable.GradientDrawable();
        background.setColor(design.soft);
        background.setShape(android.graphics.drawable.GradientDrawable.OVAL);
        close.setBackground(background);
        close.setOnClickListener(view -> finish());
        bar.addView(close, new LinearLayout.LayoutParams(dp(44), dp(44)));
        rows.addView(bar);
        if(room.isEmpty()||FirebaseAuth.getInstance().getCurrentUser()==null){
            message("Сначала войдите в группу в приложении «Рядом»");return;
        }
        DocumentReference ref=FirebaseFirestore.getInstance().collection("rooms").document(room);
        if(kind==TodayWidget.Kind.PHOTO){
            var loading=message("Загрузка заметок…");
            ref.collection("notes").orderBy("updated",com.google.firebase.firestore.Query.Direction.DESCENDING)
                .get().addOnSuccessListener(snapshot->{
                    rows.removeView(loading);
                    for(var note:snapshot){
                        if(!Schedule.text(note,"image").isEmpty())option(Schedule.text(note,"text"),note.getId());
                    }
                    if(rows.getChildCount()==1)message("В группе пока нет заметок с фото");
                }).addOnFailureListener(e->loading.setText("Не удалось загрузить заметки"));
        }else if(kind==TodayWidget.Kind.GROUP){
            option("Вся группа","");
            var loading=message("Загрузка участников…");
            var membership=ref.get();var profiles=ref.collection("profiles").get();
            Tasks.whenAllSuccess(membership,profiles).addOnSuccessListener(result->{
                rows.removeView(loading);
                Map<String,String> names=new HashMap<>();
                for(var profile:profiles.getResult())names.put(profile.getId(),Schedule.text(profile,"name"));
                if(membership.getResult().get("members") instanceof List<?> members){
                    int index=0;
                    for(Object id:members)option(names.getOrDefault(id.toString(),"Участник "+(++index)),id.toString());
                }
            }).addOnFailureListener(e->loading.setText("Не удалось загрузить участников"));
        }else{
            option("Без папки","");
            var loading=message("Загрузка папок…");
            ref.collection("folders").orderBy("name").get()
                .addOnSuccessListener(snapshot->{
                    rows.removeView(loading);
                    for(var folder:snapshot)option(Schedule.text(folder,"name"),folder.getId());
                }).addOnFailureListener(e->loading.setText("Не удалось загрузить папки"));
        }
    }

    private TextView message(String value){
        TextView text=new TextView(this);text.setText(value);text.setTextColor(design.muted);
        text.setPadding(0,dp(12),0,dp(12));rows.addView(text);return text;
    }

    private void option(String title,String target){
        Button button=new Button(this);
        button.setTypeface(design.body);button.setText(title);button.setTextColor(design.text);button.setAllCaps(false);button.setGravity(android.view.Gravity.START|android.view.Gravity.CENTER_VERTICAL);
        button.setMaxLines(2);button.setEllipsize(android.text.TextUtils.TruncateAt.END);
        button.setPadding(dp(14),0,dp(14),0);
        var surface=new android.graphics.drawable.GradientDrawable();
        surface.setColor(design.surface);surface.setCornerRadius(dp(design.radius));
        button.setBackground(surface);
        LinearLayout.LayoutParams size=new LinearLayout.LayoutParams(-1,dp(52));size.topMargin=dp(8);
        rows.addView(button,size);
        button.setOnClickListener(view->{
            if(!room.equals(AlarmReceiver.preferences(this).getString("room",""))){finish();return;}
            WidgetData.configure(this,widget,room,target);
            TodayWidget.update(this,widget);RoomSync.enqueue(this);
            setResult(RESULT_OK,new Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID,widget));
            finish();
        });
    }

    private int dp(int n){return Math.round(n*getResources().getDisplayMetrics().density);}
}
