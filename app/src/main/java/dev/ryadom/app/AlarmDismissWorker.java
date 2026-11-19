package dev.ryadom.app;

import android.content.Context;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.work.Constraints;
import androidx.work.Data;
import androidx.work.ExistingWorkPolicy;
import androidx.work.NetworkType;
import androidx.work.OneTimeWorkRequest;
import androidx.work.WorkManager;
import androidx.work.Worker;
import androidx.work.WorkerParameters;

import com.google.android.gms.tasks.Tasks;
import com.google.firebase.auth.FirebaseAuth;
import com.google.firebase.firestore.FieldValue;
import com.google.firebase.firestore.FirebaseFirestore;
import com.google.firebase.firestore.FirebaseFirestoreException;

import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;

public final class AlarmDismissWorker extends Worker {
    public AlarmDismissWorker(@NonNull Context context,@NonNull WorkerParameters params){
        super(context,params);
    }

    static void enqueue(Context context,String room,String id,String version){
        Data data=new Data.Builder().putString("room",room).putString("id",id).putString("version",version).build();
        OneTimeWorkRequest request=new OneTimeWorkRequest.Builder(AlarmDismissWorker.class)
            .setInputData(data)
            .setConstraints(new Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .build();
        WorkManager.getInstance(context).enqueueUniqueWork("dismiss-alarm:"+room+":"+id+":"+version,
            ExistingWorkPolicy.KEEP,request);
    }

    @NonNull @Override public Result doWork(){
        Context context=getApplicationContext();
        String room=getInputData().getString("room");
        String id=getInputData().getString("id");
        String version=getInputData().getString("version");
        if(room==null||id==null||version==null||!room.equals(AlarmReceiver.preferences(context).getString("room","")))
            return Result.success();
        var user=FirebaseAuth.getInstance().getCurrentUser();
        if(user==null)return Result.retry();
        var database=FirebaseFirestore.getInstance();
        var roomRef=database.collection("rooms").document(room);
        boolean legacy=Schedule.LEGACY.equals(id);
        var reference=legacy?roomRef:roomRef.collection("schedules").document(id);
        try {
            Tasks.await(database.runTransaction(transaction->{
                var current=transaction.get(reference);
                if(!current.exists()||!version.equals(Schedule.text(current,legacy?"alarmVersion":"version")))return null;
                String newVersion=UUID.randomUUID().toString();
                if(legacy){
                    transaction.update(reference,"alarmAt",0L,"alarmVersion",newVersion);
                }else if(Boolean.TRUE.equals(current.getBoolean("enabled"))){
                    String uid=user.getUid();
                    Schedule alarm=Schedule.from(current);
                    String target="other".equals(alarm.target())&&!uid.equals(alarm.author())?uid:alarm.target();
                    transaction.update(reference,"enabled",false,"version",newVersion,
                            "author",uid,"target",target,"updated",FieldValue.serverTimestamp());
                }
                return null;
            }),15,TimeUnit.SECONDS);
            RoomSync.enqueue(context);
            return Result.success();
        }catch(ExecutionException error){
            if(error.getCause() instanceof FirebaseFirestoreException firestore &&
                    firestore.getCode()==FirebaseFirestoreException.Code.PERMISSION_DENIED)return Result.failure();
            Log.w("Ryadom","Could not sync stopped alarm",error);
            return Result.retry();
        }catch(InterruptedException error){
            Thread.currentThread().interrupt();
            return Result.retry();
        }catch(java.util.concurrent.TimeoutException error){
            return Result.retry();
        }
    }
}
