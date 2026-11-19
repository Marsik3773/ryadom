package dev.ryadom.app;

import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;

import androidx.annotation.NonNull;
import androidx.work.*;

import com.google.android.gms.tasks.Tasks;
import com.google.firebase.firestore.DocumentReference;
import com.google.firebase.firestore.DocumentSnapshot;
import com.google.firebase.firestore.FieldPath;
import com.google.firebase.firestore.FieldValue;
import com.google.firebase.firestore.FirebaseFirestore;
import com.google.firebase.firestore.Source;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

public final class WidgetData {
    private static SharedPreferences store(Context ctx,int id){
        return ctx.getSharedPreferences("widget_"+id,Context.MODE_PRIVATE);
    }
    static String room(Context ctx,int id){return store(ctx,id).getString("room","");}
    static String target(Context ctx,int id){return store(ctx,id).getString("target","");}
    static void configure(Context ctx,int id,String room,String target){
        store(ctx,id).edit().clear().putString("room",room).putString("target",target).apply();
    }
    static void erase(Context ctx,int id){ctx.deleteSharedPreferences("widget_"+id);}
    static JSONObject cached(Context ctx,int id){
        if(!room(ctx,id).equals(AlarmReceiver.preferences(ctx).getString("room","")))return new JSONObject();
        try{return new JSONObject(store(ctx,id).getString("cache","{}"));}
        catch(org.json.JSONException error){return new JSONObject();}
    }

    static void refresh(Context ctx,DocumentReference ref,DocumentSnapshot room,List<Schedule> all) throws Exception {
        int[] checklist=TodayWidget.ids(ctx,TodayWidget.Kind.CHECKLIST);
        int[] photos=TodayWidget.ids(ctx,TodayWidget.Kind.PHOTO);
        int[] group=TodayWidget.ids(ctx,TodayWidget.Kind.GROUP);
        if(checklist.length+photos.length+group.length==0)return;
        Map<String,String> names=new HashMap<>();
        if(group.length+photos.length>0){
            for(var profile:Tasks.await(ref.collection("profiles").get(Source.SERVER),8,TimeUnit.SECONDS))
                names.put(profile.getId(),Schedule.text(profile,"name"));
        }
        Map<String,JSONObject> lists=new HashMap<>(), pictures=new HashMap<>();
        for(int id:checklist){
            if(!room(ctx,id).equals(ref.getId()))continue;
            String folder=target(ctx,id);
            JSONObject result=lists.get(folder);
            if(result==null){result=checklist(ref,folder);lists.put(folder,result);}
            save(ctx,id,ref.getId(),folder,result);
        }
        for(int id:photos){
            if(!room(ctx,id).equals(ref.getId()))continue;
            String note=target(ctx,id);
            if(note.isEmpty())continue;
            JSONObject result=pictures.get(note);
            if(result==null){
                var doc=Tasks.await(ref.collection("notes").document(note).get(Source.SERVER),8,TimeUnit.SECONDS);
                result=new JSONObject();
                if(doc.exists())result.put("title",Schedule.text(doc,"text")).put("image",Schedule.text(doc,"image"))
                    .put("author",names.getOrDefault(Schedule.text(doc,"author"),""));
                pictures.put(note,result);
            }
            save(ctx,id,ref.getId(),note,result);
        }
        List<?> members=room.get("members") instanceof List<?> ids?ids:java.util.Collections.emptyList();
        for(int id:group){
            if(!room(ctx,id).equals(ref.getId()))continue;
            String person=target(ctx,id);
            JSONArray result=new JSONArray();
            List<LocalAlarms.Entry> entries=new ArrayList<>();
            long now=System.currentTimeMillis();
            for(Schedule alarm:all){
                long next=alarm.next(now);
                String recipient=recipient(alarm,members);
                if(next>0&&("both".equals(recipient)||members.contains(recipient))
                        &&(person.isEmpty()||"both".equals(recipient)||person.equals(recipient)))
                    entries.add(new LocalAlarms.Entry(alarm,next));
            }
            entries.sort(Comparator.comparingLong(LocalAlarms.Entry::time));
            for(var entry:entries.subList(0,Math.min(16,entries.size()))){
                String recipient=recipient(entry.schedule(),members);
                result.put(new JSONObject().put("time",entry.time()).put("title",entry.schedule().title())
                    .put("name","both".equals(recipient)?"Вся группа":names.getOrDefault(recipient,"Участник")));
            }
            save(ctx,id,ref.getId(),person,new JSONObject()
                    .put("label",person.isEmpty()?"БУДИЛЬНИКИ ГРУППЫ":names.getOrDefault(person,"Участник"))
                    .put("alarms",result));
        }
    }

    private static String recipient(Schedule alarm,List<?> members){
        if(!"other".equals(alarm.target()))return alarm.target();
        for(Object id:members)if(!alarm.author().equals(id))return id.toString();
        return "";
    }

    private static JSONObject checklist(DocumentReference ref,String folder) throws Exception {
        String title="Без папки";
        var query=ref.collection("notes").limit(50);
        if(!folder.isEmpty()){
            var doc=Tasks.await(ref.collection("folders").document(folder).get(Source.SERVER),8,TimeUnit.SECONDS);
            if(!doc.exists())return new JSONObject().put("label","Папка удалена");
            title=Schedule.text(doc,"name");
            query=ref.collection("notes").whereEqualTo("folder",folder).limit(50);
        }
        JSONArray items=new JSONArray();
        List<DocumentSnapshot> sorted=new ArrayList<>(Tasks.await(query.get(Source.SERVER),8,TimeUnit.SECONDS).getDocuments());
        sorted.sort(Comparator.<DocumentSnapshot,Boolean>comparing(note->!Boolean.TRUE.equals(note.getBoolean("pinned"))));
        for(var doc:sorted){
            if(Boolean.TRUE.equals(doc.getBoolean("archived")))continue;
            if(folder.isEmpty()&&!Schedule.text(doc,"folder").isEmpty())continue;
            List<NoteItems.Item> noteItems=NoteItems.read(doc);
            if(noteItems.isEmpty()){
                items.put(new JSONObject().put("note",doc.getId()).put("item","")
                    .put("text",Schedule.text(doc,"text")).put("done",Boolean.TRUE.equals(doc.getBoolean("done"))));
            }
            for(var item:noteItems){
                items.put(new JSONObject().put("note",doc.getId()).put("item",item.id())
                        .put("text",item.text()).put("done",item.done()));
                if(items.length()>=24)break;
            }
            if(items.length()>=24)break;
        }
        return new JSONObject().put("label",title).put("items",items);
    }

    private static void save(Context ctx,int id,String room,String target,JSONObject result){
        if(room(ctx,id).equals(room)&&target(ctx,id).equals(target)
                &&room.equals(AlarmReceiver.preferences(ctx).getString("room","")))
            store(ctx,id).edit().putString("cache",result.toString()).apply();
    }

    static PendingIntent toggleIntent(Context ctx,int id,JSONObject item){
        var note=item.optString("note");var key=item.optString("item");boolean done=item.optBoolean("done");
        Intent intent=new Intent(ctx,TodayWidget.Checklist.class)
            .setAction("dev.ryadom.app.WIDGET_CHECK")
            .setData(Uri.parse("ryadom://check/"+id).buildUpon().appendPath(note).appendPath(key).build())
            .putExtra("widget",id).putExtra("room",room(ctx,id)).putExtra("note",note).putExtra("item",key).putExtra("done",!done);
        return PendingIntent.getBroadcast(ctx,0,intent,PendingIntent.FLAG_UPDATE_CURRENT|PendingIntent.FLAG_IMMUTABLE);
    }

    static void enqueueToggle(Context ctx,Intent intent){
        Data info=new Data.Builder().putInt("widget",intent.getIntExtra("widget",-1))
            .putString("room",intent.getStringExtra("room")).putString("note",intent.getStringExtra("note"))
            .putString("item",intent.getStringExtra("item")).putBoolean("done",intent.getBooleanExtra("done",false)).build();
        WorkManager.getInstance(ctx).enqueue(new OneTimeWorkRequest.Builder(CheckWorker.class).setInputData(info)
            .setConstraints(new Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()).build());
    }

    public static final class CheckWorker extends Worker {
        public CheckWorker(@NonNull Context context,@NonNull WorkerParameters params){super(context,params);}
        @NonNull @Override public Result doWork(){
            Context ctx=getApplicationContext();
            Data info=getInputData();int id=info.getInt("widget",-1);
            String room=info.getString("room"),note=info.getString("note"),item=info.getString("item");
            if(room==null||room.isEmpty()||note==null||item==null||id<0||!room.equals(room(ctx,id))
                    ||!room.equals(AlarmReceiver.preferences(ctx).getString("room","")))return Result.success();
            var doc=FirebaseFirestore.getInstance().collection("rooms").document(room).collection("notes").document(note);
            try{
                Tasks.await(FirebaseFirestore.getInstance().runTransaction(transaction->{
                    var current=transaction.get(doc);
                    if(current.exists()&&!Boolean.TRUE.equals(current.getBoolean("archived"))
                            &&target(ctx,id).equals(Schedule.text(current,"folder"))){
                        boolean done=info.getBoolean("done",false);
                        if(item.isEmpty()){
                            if(NoteItems.read(current).isEmpty())transaction.update(doc,"done",done,"updated",FieldValue.serverTimestamp());
                        }else if(NoteItems.read(current).stream().anyMatch(value->value.id().equals(item))){
                            transaction.update(doc,FieldPath.of("items",item,"done"),done,
                                FieldPath.of("updated"),FieldValue.serverTimestamp());
                        }
                    }
                    return null;
                }),12,TimeUnit.SECONDS);
                RoomSync.enqueue(ctx);
                return Result.success();
            }catch(Exception error){return getRunAttemptCount()<2?Result.retry():Result.failure();}
        }
    }
}
