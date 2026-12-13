package dev.ryadom.app;

import android.app.Activity;
import android.content.Intent;
import android.widget.ScrollView;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

public final class RingingActivity extends Activity {
    private final Handler handler=new Handler(Looper.getMainLooper());
    private final Runnable check=new Runnable(){
        @Override public void run(){
            if(!AlarmSound.ringing()){finish();return;}
            handler.postDelayed(this,500);
        }
    };

    @Override protected void onCreate(Bundle state){
        super.onCreate(state);
        if(!AlarmSound.ringing()){finish();return;}
        Design design=new Design(this,AlarmReceiver.preferences(this));
        LinearLayout page=new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);page.setGravity(Gravity.CENTER);
        page.setPadding(dp(26),dp(32),dp(26),dp(32));page.setBackgroundColor(design.background);
        getWindow().setStatusBarColor(design.background);getWindow().setNavigationBarColor(design.background);
        TextView time=new TextView(this);time.setText(Design.formatTime(System.currentTimeMillis()));
        time.setTextSize(68);time.setTypeface(design.clock);time.setTextColor(design.text);time.setGravity(Gravity.CENTER);
        time.setMaxLines(1);
        time.setAutoSizeTextTypeUniformWithConfiguration(32, 72, 1, android.util.TypedValue.COMPLEX_UNIT_SP);
        time.setLetterSpacing(-.04f);
        page.addView(time);
        TextView title=new TextView(this);title.setText(AlarmSound.ringingTitle);title.setTypeface(design.body);
        title.setTextSize(22);title.setTextColor(design.text);title.setGravity(Gravity.CENTER);page.addView(title);
        control(page,"Остановить",design.accent,design.surface,()->stop(false));
        int minutes=AlarmReceiver.preferences(this).getInt("snoozeMinutes",5);
        if (AlarmSound.canSnooze()) control(page,"Отложить на "+minutes+" мин",design.soft,design.text,()->stop(true));
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setBackgroundColor(design.background);
        scroll.addView(page);
        design.applyInsets(getWindow(), scroll);
        setContentView(scroll);
        handler.post(check);
    }

    private void control(LinearLayout page,String caption,int color,int text,Runnable action){
        Button button=new Button(this);button.setAllCaps(false);button.setText(caption);button.setTextColor(text);
        GradientDrawable background=new GradientDrawable();background.setColor(color);background.setCornerRadius(dp(30));
        button.setTextSize(16);
        button.setMinHeight(dp(56));
        button.setBackground(background);button.setOnClickListener(view->action.run());
        LinearLayout.LayoutParams size=new LinearLayout.LayoutParams(-1,-2);size.topMargin=dp(16);page.addView(button,size);
    }

    private void stop(boolean snooze){
        if(snooze)AlarmSound.defer(this);
        else AlarmSound.dismiss(this);
        finish();
    }

    @Override protected void onDestroy(){handler.removeCallbacks(check);super.onDestroy();}
    private int dp(int value){return Math.round(value*getResources().getDisplayMetrics().density);}
}
