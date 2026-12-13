package dev.ryadom.app;

import android.Manifest;
import android.animation.ObjectAnimator;
import android.animation.PropertyValuesHolder;
import android.animation.StateListAnimator;
import android.animation.ValueAnimator;
import android.app.Activity;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.media.RingtoneManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.CancellationSignal;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.InputFilter;
import android.view.ContextThemeWrapper;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ImageView;
import android.widget.PopupWindow;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;
import androidx.credentials.CredentialManager;
import androidx.credentials.CredentialManagerCallback;
import androidx.credentials.CustomCredential;
import androidx.credentials.GetCredentialRequest;
import androidx.credentials.GetCredentialResponse;
import androidx.credentials.exceptions.GetCredentialCancellationException;
import androidx.credentials.exceptions.GetCredentialException;
import com.google.firebase.auth.FirebaseAuth;
import com.google.firebase.auth.FirebaseAuthUserCollisionException;
import com.google.firebase.auth.GoogleAuthProvider;
import com.google.android.libraries.identity.googleid.GetSignInWithGoogleOption;
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential;
import com.google.android.gms.tasks.Task;
import com.google.firebase.firestore.DocumentReference;
import com.google.firebase.firestore.DocumentSnapshot;
import com.google.firebase.firestore.FieldPath;
import com.google.firebase.firestore.FieldValue;
import com.google.firebase.firestore.FirebaseFirestore;
import com.google.firebase.firestore.ListenerRegistration;
import com.google.firebase.firestore.MetadataChanges;
import com.google.firebase.firestore.Query;
import com.google.firebase.firestore.SetOptions;
import com.google.firebase.firestore.Source;
import java.security.SecureRandom;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.Set;
import java.util.function.IntConsumer;
import java.util.function.LongConsumer;
import java.util.function.Consumer;

public final class MainActivity extends Activity {
    private static final Locale RU = new Locale("ru", "RU");
    private static final String[] SECTIONS = {"today", "alarms", "notes", "settings"};
    private static final String[] LABELS = {"Сегодня", "Будильники", "Заметки", "Настройки"};
    private static final int[] ICONS = {R.drawable.ic_today, R.drawable.ic_alarm,
            R.drawable.ic_notes, R.drawable.ic_settings};
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final List<ListenerRegistration> subscriptions = new ArrayList<>();
    private final List<DocumentSnapshot> notes = new ArrayList<>();
    private final List<Schedule> alarms = new ArrayList<>();
    private final Runnable synchronize = () -> RoomSync.enqueue(this);
    private final Runnable redraw = () -> render(false);
    private final Runnable redrawAlarms = this::refreshAlarmViews;
    private final Runnable refreshClock = new Runnable() {
        @Override public void run() {
            if (visible) {
                publishTimeZone();
                if ("today".equals(screen) && !LocalDate.now().equals(displayedToday)) requestRender();
                else requestAlarmRender();
                handler.postDelayed(this, 30_000);
            }
        }
    };
    private final SharedPreferences.OnSharedPreferenceChangeListener localChanges = (store, key) -> {
        if (key != null && key.startsWith("dismissed_alarm_")) requestAlarmRender();
    };
    private FirebaseFirestore database;
    private SharedPreferences preferences;
    private DocumentSnapshot room;
    private String roomId, uid, issue;
    private Intent widgetRequest;
    private boolean widgetPickPhoto;
    private boolean widgetNotesLoaded, widgetFoldersLoaded;
    private String screen = "today";
    private boolean archive, visible, busy, schedulesLoaded;
    private boolean googleInProgress, searchedGroups;
    private boolean localSchedulesReady;
    private int alarmFilter = 0;
    private final Set<String> selectedAlarms = new LinkedHashSet<>();
    private final Set<String> selectedNotes = new LinkedHashSet<>();
    private final Map<String, DocumentSnapshot> profiles = new HashMap<>(), folders = new java.util.TreeMap<>();
    private String folderFilter = "*", personFilter = "", noteQuery = "";
    private int alarmVisibility;
    private EditText noteSearch;
    private final Map<String, Schedule> pendingAlarms = new HashMap<>();
    private String legacyMigrationId;
    private String publishedZone;
    private View choiceAnchor;
    private Design design;
    private LinearLayout root, header, content, navigation;
    private ScrollView scroll;
    private LinearLayout alarmList, nextAlarmPanel, presetPanel;
    private final Map<String, AlarmPreset> alarmPresets = new LinkedHashMap<>();
    private final Set<String> applyingPresets = new LinkedHashSet<>();
    private final Set<String> sendingWake = new LinkedHashSet<>();
    private TextView emptyAlarmList;
    private AlarmCard upcomingCard;
    private View allowNextAlarm;
    private LocalDate displayedToday;
    private boolean displayedRinging;
    private final Map<String, AlarmCard> alarmCards = new LinkedHashMap<>();

    @Override public void onCreate(Bundle saved) {
        super.onCreate(saved);
        preferences = AlarmReceiver.preferences(this);
        preferences.registerOnSharedPreferenceChangeListener(localChanges);
        roomId = preferences.getString("room", "");
        database = FirebaseFirestore.getInstance();
        chooseScreen(saved == null ? getIntent().getStringExtra("screen") : saved.getString("screen"));
        archive = saved != null && saved.getBoolean("archive");
        build();
        widgetRequest=saved==null&&getIntent().hasExtra("widget_action")?getIntent():null;
        render(true);
        var current = FirebaseAuth.getInstance().getCurrentUser();
        if (current != null && current.isAnonymous() && preferences.getString("nickname", "").isEmpty()) {
            handler.post(() -> editProfile(true));
        }
    }

    @Override public void onSaveInstanceState(Bundle state) {
        state.putString("screen", screen);
        state.putBoolean("archive", archive);
        super.onSaveInstanceState(state);
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        widgetRequest=intent.hasExtra("widget_action")?intent:null;
        if (intent.getStringExtra("screen") != null) {
            chooseScreen(intent.getStringExtra("screen"));
            render(true);
        }
    }

    @Override protected void onStart() {
        super.onStart();
        visible = true;
        publishedZone = null;
        if (uid == null) connect();
        else subscribe();
        handler.postDelayed(refreshClock, 30_000);
    }

    @Override protected void onResume() {
        super.onResume();
        if(AlarmSound.ringing())startActivity(new Intent(this,RingingActivity.class));
        if (!roomId.isEmpty()) LocalAlarms.settingsChanged(this);
        if(!preferences.getString("nickname","").isEmpty())offerAlarmPermissions();
        BackgroundSync.start(this);
        if(preferences.getBoolean("awaitAlarmPermission",false)&&AlarmReceiver.canSchedule(this)){
            preferences.edit().remove("awaitAlarmPermission").apply();
            requestNotifications();
        }
        render(false);
    }

    @Override protected void onStop() {
        visible = false;
        root.removeCallbacks(redraw);
        root.removeCallbacks(redrawAlarms);
        handler.removeCallbacks(refreshClock);
        unsubscribe();
        super.onStop();
    }

    @Override protected void onDestroy() {
        handler.removeCallbacksAndMessages(null);
        preferences.unregisterOnSharedPreferenceChangeListener(localChanges);
        super.onDestroy();
    }

    private void chooseScreen(String name) {
        if (name == null) return;
        for (String candidate : SECTIONS) if (candidate.equals(name)) screen = name;
    }

    private void build() {
        root = column();root.setFocusableInTouchMode(true);
        header = column();
        navigation = new LinearLayout(this);
        scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        content = column();
        scroll.addView(content);
        root.addView(header);
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        root.addView(navigation);
        root.setOnApplyWindowInsetsListener((view, insets) -> {
            if (Build.VERSION.SDK_INT >= 30) {
                android.graphics.Insets safe = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                root.setPadding(safe.left, safe.top, safe.right, safe.bottom);
            }
            return insets;
        });
        setContentView(root);
    }

    private void connect() {
        var auth = FirebaseAuth.getInstance();
        var current = auth.getCurrentUser();
        if (current != null) {
            uid = current.getUid();
            subscribe();
            if (!current.isAnonymous() && roomId.isEmpty() && !searchedGroups) restoreGroups();
            return;
        }
        if (googleClientId() != 0 || busy) return;
        busy = true;
        issue = null;
        render(false);
        auth.signInAnonymously().addOnSuccessListener(result -> {
            if (isDestroyed()) return;
            uid = result.getUser().getUid();
            busy = false;
            if (!visible) return;
            subscribe();
            if (preferences.getString("nickname", "").isEmpty()) editProfile(true);
        }).addOnFailureListener(error -> fail("Не удалось подключиться к Firebase. Проверьте интернет."));
    }

    private int googleClientId() {
        return getResources().getIdentifier("default_web_client_id", "string", getPackageName());
    }

    private void googleSignIn() {
        if (googleInProgress) return;
        int resource = googleClientId();
        if (resource == 0) {
            tell("Вход через Google ещё не настроен для этой сборки.");
            return;
        }
        var auth = FirebaseAuth.getInstance();
        var original = auth.getCurrentUser();
        var option = new GetSignInWithGoogleOption.Builder(getString(resource)).build();
        var request = new GetCredentialRequest.Builder().addCredentialOption(option).build();
        googleInProgress = true;
        CredentialManager.create(this).getCredentialAsync(this, request, new CancellationSignal(), getMainExecutor(),
                new CredentialManagerCallback<GetCredentialResponse, GetCredentialException>() {
                    @Override public void onResult(GetCredentialResponse response) {
                        if (isDestroyed()) return;
                        try {
                            if (!(response.getCredential() instanceof CustomCredential credential)
                                    || !GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL.equals(credential.getType())) {
                                throw new IllegalArgumentException("Unexpected credential");
                            }
                            var token = GoogleIdTokenCredential.createFrom(credential.getData()).getIdToken();
                            var google = GoogleAuthProvider.getCredential(token, null);
                            var task = original != null ? original.linkWithCredential(google) : auth.signInWithCredential(google);
                            task.addOnCompleteListener(MainActivity.this, result -> {
                                googleInProgress = false;
                                if (result.isSuccessful()) {
                                    connect();
                                    if (original != null) tell("Google привязан. Группа и профиль сохранены.");
                                } else if (result.getException() instanceof FirebaseAuthUserCollisionException) {
                                    tell("Эта почта уже связана с другим профилем. Выберите другую почту. Ваш профиль сохранён.");
                                } else {
                                    tell("Не удалось подключить Google. Текущий профиль сохранён.");
                                }
                            });
                        } catch (Exception error) {
                            googleInProgress = false;
                            tell("Не удалось получить данные аккаунта Google.");
                        }
                    }

                    @Override public void onError(GetCredentialException error) {
                        googleInProgress = false;
                        if (!(error instanceof GetCredentialCancellationException)) tell("Не удалось открыть вход через Google.");
                    }
                });
    }

    private void restoreGroups() {
        if (uid == null || busy) return;
        searchedGroups = true;
        String account = uid;
        database.collection("rooms").whereArrayContains("members", account).get()
                .addOnSuccessListener(snapshot -> {
                    if (isDestroyed() || !account.equals(uid) || !roomId.isEmpty() || snapshot.isEmpty()) return;
                    List<DocumentSnapshot> groups = snapshot.getDocuments();
                    if (groups.size() == 1) {
                        openRoom(groups.get(0).getId());
                    } else if (visible) {
                        String[] labels = new String[groups.size()];
                        for (int i = 0; i < labels.length; i++) labels[i] = "Группа " + (i + 1)
                                + " · " + groups.get(i).getId().substring(0, 6);
                        choose("Ваши группы", labels, -1, index -> openRoom(groups.get(index).getId()));
                    }
                })
                .addOnFailureListener(error -> android.util.Log.w("Ryadom", "Could not discover groups", error));
    }

    private DocumentReference roomRef() { return database.collection("rooms").document(roomId); }

    private void unsubscribe() {
        for (ListenerRegistration listener : subscriptions) listener.remove();
        subscriptions.clear();
    }

    private void subscribe() {
        unsubscribe();
        if (!roomId.isEmpty()) {
            DocumentReference reference = roomRef();
            subscriptions.add(reference.addSnapshotListener(MetadataChanges.INCLUDE, (snapshot, error) -> {
                String previousIssue = issue;
                boolean redrawRoom = false;
                if(error!=null&&error.getCode()==com.google.firebase.firestore.FirebaseFirestoreException.Code.PERMISSION_DENIED){
                    clearRoom();tell("Доступ к группе прекращён");return;
                }
                if (error != null) {
                    issue = "Не удалось открыть пространство.";
                } else if (snapshot != null && snapshot.exists()) {
                    issue = null;
                    boolean changed = room == null || !Objects.equals(room.getData(), snapshot.getData());
                    redrawRoom = changed || room.getMetadata().isFromCache() != snapshot.getMetadata().isFromCache();
                    room = snapshot;
                    if (Schedule.legacy(room) == null && !snapshot.getMetadata().hasPendingWrites()) legacyMigrationId = null;
                    if (changed) refreshSharedAlarms();
                    queueSync(snapshot.getMetadata());
                }
                if (redrawRoom || !Objects.equals(previousIssue, issue)) requestRender();
            }));
            subscriptions.add(reference.collection("schedules").addSnapshotListener(MetadataChanges.INCLUDE, (snapshot, error) -> {
                if (snapshot == null) return;
                List<Schedule> previous = new ArrayList<>(alarms);
                alarms.clear();
                for (DocumentSnapshot document : snapshot) {
                    Schedule alarm = Schedule.from(document);
                    alarms.add(alarm);
                    Schedule pending = pendingAlarms.get(alarm.id());
                    if (pending != null && pending.version().equals(alarm.version())) pendingAlarms.remove(alarm.id());
                }
                Set<String> present = new LinkedHashSet<>();
                for (Schedule alarm : alarms) present.add(alarm.id());
                present.addAll(pendingAlarms.keySet());
                if (room != null && Schedule.legacy(room) != null) present.add(Schedule.LEGACY);
                boolean selectionChanged = selectedAlarms.retainAll(present);
                boolean changed = !schedulesLoaded || !previous.equals(alarms);
                schedulesLoaded = true;
                boolean ready = !snapshot.getMetadata().isFromCache() || !snapshot.isEmpty();
                if (ready && (changed || !localSchedulesReady)) {
                    localSchedulesReady = true;
                    refreshSharedAlarms();
                }
                if (selectionChanged) requestRender();
                else if (changed) requestAlarmRender();
                queueSync(snapshot.getMetadata());
            }));
            subscriptions.add(reference.collection("notes").orderBy("updated", Query.Direction.DESCENDING)
                    .addSnapshotListener(MetadataChanges.INCLUDE, (snapshot, error) -> {
                        if (snapshot == null) return;
                        boolean widgetReady = !widgetNotesLoaded && !snapshot.getMetadata().isFromCache();
                        widgetNotesLoaded=!snapshot.getMetadata().isFromCache();
                        boolean changed = !snapshot.getDocumentChanges().isEmpty();
                        notes.clear();
                        notes.addAll(snapshot.getDocuments());
                        Set<String> present = new LinkedHashSet<>();
                        for (DocumentSnapshot note : notes) present.add(note.getId());
                        selectedNotes.retainAll(present);
                        queueSync(snapshot.getMetadata());
                        if ((widgetRequest != null && widgetReady) ||
                                (changed && ("today".equals(screen) || "notes".equals(screen)))) requestRender();
                    }));
            subscriptions.add(reference.collection("alarmPresets").addSnapshotListener((snapshot, error) -> {
                if (snapshot == null || !reference.getId().equals(roomId)) return;
                alarmPresets.clear();
                for (DocumentSnapshot item : snapshot) alarmPresets.put(item.getId(), AlarmPreset.from(item));
                requestAlarmRender();
            }));
            listenStates(reference,"profiles",profiles); listenStates(reference,"folders",folders);
            RoomSync.periodic(this);
        }
        render(false);
    }

    private void listenStates(DocumentReference roomReference, String collection, Map<String, DocumentSnapshot> target) {
        subscriptions.add(roomReference.collection(collection).addSnapshotListener(MetadataChanges.INCLUDE, (snapshot, error) -> {
            if (snapshot == null) return;
            boolean widgetReady = target == folders && !widgetFoldersLoaded && !snapshot.getMetadata().isFromCache();
            if (target == folders) widgetFoldersLoaded = !snapshot.getMetadata().isFromCache();
            Map<String, DocumentSnapshot> previous = new HashMap<>(target);
            target.clear();
            for (DocumentSnapshot item : snapshot) {
                if (target == profiles || !item.getMetadata().hasPendingWrites()) target.put(item.getId(), item);
            }
            if (target == profiles) publishTimeZone();
            boolean changed = previous.size() != target.size() || target.entrySet().stream().anyMatch(entry -> {
                DocumentSnapshot before = previous.get(entry.getKey());
                return before == null || !Objects.equals(before.getData(), entry.getValue().getData());
            });
            if ((widgetRequest != null && widgetReady) || (changed && (target == profiles || "notes".equals(screen)))) {
                requestRender();
            }
        }));
    }

    private void queueSync(com.google.firebase.firestore.SnapshotMetadata metadata) {
        if (metadata.isFromCache() || metadata.hasPendingWrites()) return;
        handler.removeCallbacks(synchronize);
        handler.postDelayed(synchronize, 300);
    }

    private void createRoom() {
        if (busy) return;
        byte[] random = new byte[24];
        new SecureRandom().nextBytes(random);
        String code = android.util.Base64.encodeToString(random, android.util.Base64.URL_SAFE | android.util.Base64.NO_WRAP);
        Map<String, Object> fields = new HashMap<>();
        fields.put("members", Collections.singletonList(uid));
        fields.put("alarmAt", 0L);
        fields.put("alarmVersion", "");
        busy = true;
        render(false);
        database.collection("rooms").document(code).set(fields).addOnSuccessListener(value -> openRoom(code))
                .addOnFailureListener(error -> fail("Не удалось создать пространство."));
    }

    private void joinRoom() {
        EditText code = input("Код приглашения", 100, 1);
        customPrompt("Присоединиться",code,"Войти",dialog->{
            String value = code.getText().toString().trim();
            if (!value.matches("[A-Za-z0-9_-]{32}")) {
                code.setError("Проверьте код приглашения.");
                return;
            }
            dialog.dismiss();
            busy = true;
            render(false);
            DocumentReference reference = database.collection("rooms").document(value);
            reference.update("members", FieldValue.arrayUnion(uid)).addOnSuccessListener(result -> openRoom(value))
                    .addOnFailureListener(error -> reference.get(Source.SERVER)
                            .addOnSuccessListener(snapshot -> {
                                if (snapshot.exists()) openRoom(value);
                                else fail("Приглашение больше не действует.");
                            })
                            .addOnFailureListener(failure -> fail("Код недействителен или в группе уже десять участников.")));
        });
    }

    private void openRoom(String code) {
        if (isDestroyed()) return;
        busy = false;
        issue = null;
        roomId = code;
        widgetNotesLoaded=false;widgetFoldersLoaded=false;
        selectedAlarms.clear();
        selectedNotes.clear();
        preferences.edit().putString("room", code).apply();
        DocumentReference profileRef = roomRef().collection("profiles").document(uid);
        Map<String, Object> profileSeed = profileFields();
        database.runTransaction(transaction -> {
            DocumentSnapshot profile = transaction.get(profileRef);
            if (!profile.exists() && !profileSeed.isEmpty()) transaction.set(profileRef, profileSeed);
            return profile;
        }).addOnSuccessListener(profile -> {
            if (!code.equals(roomId) || isDestroyed()) return;
            if (profile.exists()) adoptProfile(profile);
        });
        if(visible) BackgroundSync.start(this);
        if (visible) subscribe();
    }

    private void clearRoom(){
        unsubscribe();roomId="";room=null;profiles.clear();folders.clear();newFolderNames.clear();alarms.clear();notes.clear();
        selectedAlarms.clear();selectedNotes.clear();
        alarmPresets.clear();applyingPresets.clear();sendingWake.clear();
        pendingAlarms.clear();legacyMigrationId=null;publishedZone=null;schedulesLoaded=false;localSchedulesReady=false;
        personFilter="";folderFilter="*";archive=false;alarmFilter=0;screen="today";issue=null;
        preferences.edit().remove("room").remove("widget_note").apply();
        BackgroundSync.start(this);
        LocalAlarms.clear(this);
        stopService(new Intent(this,AlarmSound.class));
        render(true);
    }

    private void addMemberAvatar(LinearLayout row, String id) {
        var image = photoBitmap(profilePhoto(id));
        View avatar;
        if (image != null) {
            avatar = avatarView(image, profileName(id), null);
        } else {
            TextView initial = text(profileAvatar(id), 16, design.accent, true);
            initial.setGravity(Gravity.CENTER);
            initial.setBackground(shape(design.soft, 20, 0));
            avatar = initial;
        }
        avatar.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        LinearLayout.LayoutParams size = new LinearLayout.LayoutParams(dp(40), dp(40));
        size.setMarginEnd(dp(10));
        row.addView(avatar, size);
    }

    private void showMembers(){
        List<String> ids=members();
        if(ids.isEmpty())return;
        boolean owner=uid.equals(ids.get(0));
        LinearLayout list=column();
        for(String id:ids){
            LinearLayout item=row();
            addMemberAvatar(item, id);
            String suffix=id.equals(ids.get(0))?" · Владелец":"";
            item.addView(text(profileName(id)+(id.equals(uid)?" (вы)":"")+suffix,15,design.text,false),
                new LinearLayout.LayoutParams(0,-2,1));

            if(owner&&!id.equals(uid))item.addView(smallButton("Исключить",false,()->{
                customPrompt("Исключить участника?",text(profileName(id),16,design.text,false),"Исключить",window->{
                    roomRef().update("members",FieldValue.arrayRemove(id),"removed",FieldValue.arrayUnion(id))
                        .addOnSuccessListener(x->{window.dismiss();}).addOnFailureListener(e->tell("Не удалось исключить участника"));
                });
            }));
            item.setMinimumHeight(dp(56));
            list.addView(item,new LinearLayout.LayoutParams(-1,-2));
        }
        customPrompt("Участники группы", list, null, null);
    }

    private void leaveGroup(){
        customPrompt("Выйти из группы?",text("Будильники группы будут сняты с этого телефона.",15,design.text,false),"Выйти",window->{
            roomRef().update("members",FieldValue.arrayRemove(uid))
                .addOnSuccessListener(x->{window.dismiss();if(!roomId.isEmpty())clearRoom();})
                .addOnFailureListener(e->tell("Не удалось выйти из группы"));
        });
    }

    private void shareCode() {
        Intent intent = new Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, roomId);
        startActivity(Intent.createChooser(intent, "Отправить код приглашения"));
    }

    private List<String> members() {
        List<String> result=new ArrayList<>();
        if(room!=null && room.get("members") instanceof List<?> list)
            for(Object id:list) if(id instanceof String value) result.add(value);
        return result;
    }
    private String profileName(String id){
        DocumentSnapshot doc=profiles.get(id);
        if(doc!=null)return Schedule.text(doc,"name");
        int index=members().indexOf(id);
        return index<0?"Участник":"Участник "+(index+1);
    }
    private String profileAvatar(String id) {
        String avatar = profiles.containsKey(id) ? Schedule.text(profiles.get(id), "avatar") : "";
        if (!avatar.isEmpty() && !"●".equals(avatar)) return avatar;
        String name = profileName(id).trim();
        return name.isEmpty() ? "Я" : name.substring(0, name.offsetByCodePoints(0, 1)).toUpperCase(RU);
    }
    private String resolved(Schedule a){
        if(!"other".equals(a.target()))return a.target();
        for(String id:members())if(!id.equals(a.author()))return id;
        return "other";
    }
    private java.util.function.Consumer<String> photoReceiver;

    private android.graphics.Bitmap photoBitmap(String value){
        return value.isEmpty() ? null : NotePhoto.thumbnail(value);
    }

    private ImageView avatarView(android.graphics.Bitmap image,String description,Runnable click){
        var photo=new ImageView(this);photo.setImageBitmap(image);photo.setScaleType(ImageView.ScaleType.CENTER_CROP);
        photo.setBackground(shape(design.surface,30,0));photo.setClipToOutline(true);photo.setContentDescription(description);
        if(click!=null)photo.setOnClickListener(view->click.run());
        return photo;
    }

    private String profilePhoto(String id){
        return profiles.containsKey(id)?Schedule.text(profiles.get(id),"photo"):"";
    }

    private void profileEditor(){editProfile(false);}
    private void editProfile(boolean required){
        EditText name=input("Ваше имя",40,1);name.setText(preferences.getString("nickname",""));
        String[] photo={preferences.getString("profilePhoto",profilePhoto(uid))};
        ImageView preview=new ImageView(this); preview.setScaleType(ImageView.ScaleType.CENTER_CROP);
        preview.setImageBitmap(photoBitmap(photo[0]));
        LinearLayout body=column();
        preview.setBackground(shape(design.soft, 40, 0));
        preview.setClipToOutline(true);
        preview.setVisibility(preview.getDrawable() == null ? View.GONE : View.VISIBLE);
        body.addView(preview,new LinearLayout.LayoutParams(dp(80),dp(80)));
        body.addView(name);
        body.addView(smallButton("Выбрать фотографию",false,()->{
            photoReceiver=value->{photo[0]=value;preview.setImageBitmap(photoBitmap(value));preview.setVisibility(View.VISIBLE);};
            startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT).setType("image/*")
                    .addCategory(Intent.CATEGORY_OPENABLE),5);
        }));
        customPrompt("Мой профиль",body,"Сохранить",editor->{
            String value=name.getText().toString().trim();
            if(value.isEmpty()){name.setError("Введите имя");return;}
            preferences.edit().putString("nickname",value).putString("profilePhoto",photo[0]).apply();
            publishProfile();
            editor.dismiss();render(false);
            if(required)offerAlarmPermissions();
        },required);
    }

    private void publishProfile(){
        if(uid==null||roomId.isEmpty())return;
        Map<String, Object> profile = profileFields();
        if (profile.isEmpty()) return;
        roomRef().collection("profiles").document(uid).set(profile, SetOptions.merge())
            .addOnFailureListener(e->tell("Не удалось синхронизировать профиль"));
    }

    private Map<String, Object> profileFields() {
        String name=preferences.getString("nickname","");
        if (name.isEmpty()) {
            var current = FirebaseAuth.getInstance().getCurrentUser();
            if (current == null || current.getDisplayName() == null) return Collections.emptyMap();
            name = current.getDisplayName().trim();
            if (name.isEmpty()) return Collections.emptyMap();
            if (name.length() > 40) name = name.substring(0, 40);
        }
        Map<String,Object> profile=new HashMap<>();
        profile.put("name",name);profile.put("avatar","●");
        profile.put("photo",preferences.getString("profilePhoto",""));
        return profile;
    }

    private void adoptProfile(DocumentSnapshot profile) {
        if (!preferences.getString("nickname", "").isEmpty()) return;
        preferences.edit().putString("nickname", Schedule.text(profile, "name"))
                .putString("profilePhoto", Schedule.text(profile, "photo")).apply();
        requestRender();
    }

    private void publishTimeZone() {
        DocumentSnapshot profile = profiles.get(uid);
        if (profile == null || roomId.isEmpty()) return;
        String zone = ZoneId.systemDefault().getId();
        if (zone.equals(publishedZone) || zone.equals(Schedule.text(profile, "zone"))) return;
        publishedZone = zone;
        profile.getReference().update("zone", zone)
                .addOnFailureListener(error -> android.util.Log.w("Ryadom", "Could not sync time zone", error));
    }
    private String encodePhoto(Uri uri) throws java.io.IOException{
        var resolver=getContentResolver();
        var opts=new android.graphics.BitmapFactory.Options();opts.inJustDecodeBounds=true;
        try(var in=resolver.openInputStream(uri)){android.graphics.BitmapFactory.decodeStream(in,null,opts);}
        if(opts.outWidth<=0||opts.outHeight<=0)throw new java.io.IOException();
        opts.inJustDecodeBounds=false;opts.inSampleSize=1;
        while(Math.max(opts.outHeight,opts.outWidth)/opts.inSampleSize>512)opts.inSampleSize*=2;
        android.graphics.Bitmap original;
        try(var in=resolver.openInputStream(uri)){original=android.graphics.BitmapFactory.decodeStream(in,null,opts);}
        if(original==null)throw new java.io.IOException();
        int edge=Math.min(original.getWidth(),original.getHeight());
        var square=android.graphics.Bitmap.createBitmap(original,(original.getWidth()-edge)/2,(original.getHeight()-edge)/2,edge,edge);
        var scaled=android.graphics.Bitmap.createScaledBitmap(square,160,160,true);
        var output=new java.io.ByteArrayOutputStream();
        scaled.compress(android.graphics.Bitmap.CompressFormat.JPEG,82,output);
        return android.util.Base64.encodeToString(output.toByteArray(),android.util.Base64.NO_WRAP);
    }

    private android.app.Dialog customPrompt(String title,View body,String action,java.util.function.Consumer<android.app.Dialog> onAction){
        return customPrompt(title,body,action,onAction,false);
    }
    private android.app.Dialog customPrompt(String title, View body, String action, java.util.function.Consumer<android.app.Dialog> onAction,boolean required){
        android.app.Dialog window = new android.app.Dialog(this);
        LinearLayout panel = column();
        panel.setPadding(dp(18), dp(14), dp(18), dp(18));
        panel.setBackground(shape(design.surface, 24, design.line));
        window.setCancelable(!required);
        panel.addView(dialogHeader(title, required ? null : window::dismiss));
        ScrollView scroll = new ScrollView(this);
        scroll.addView(body);
        panel.addView(scroll, new LinearLayout.LayoutParams(-1, -2, 1));
        if (action != null) button(panel, action, true, () -> onAction.accept(window));
        window.setContentView(panel);
        window.getWindow().setBackgroundDrawableResource(android.R.color.transparent);
        window.getWindow().setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        window.show();
        window.getWindow().setLayout(Math.min(getResources().getDisplayMetrics().widthPixels - dp(32), dp(450)), -2);
        animateIn(panel, 6, 160);
        return window;
    }

    private LinearLayout dialogHeader(String title, Runnable close) {
        LinearLayout bar = row();
        bar.setPadding(0, 0, 0, dp(8));
        TextView heading = text(title, 21, design.text, true);
        heading.setLetterSpacing(-.025f);
        bar.addView(heading, new LinearLayout.LayoutParams(0, -2, 1));
        if (close != null) bar.addView(iconButton(R.drawable.ic_close, "Закрыть", close),
                new LinearLayout.LayoutParams(dp(44), dp(44)));
        return bar;
    }

    private void pickMember(View anchor){
        List<String> labels=new ArrayList<>();List<Runnable> actions=new ArrayList<>();
        for(String id:members())if(!id.equals(uid)){labels.add(profileName(id));actions.add(()->{
            personFilter=id;alarmFilter=2;selectedAlarms.clear();render(true);});}
        showPopup(anchor,labels,actions);
    }
    private boolean inFolder(DocumentSnapshot note){String id=Schedule.text(note,"folder");
        return archive || "*".equals(folderFilter) || folderFilter.equals(folders.containsKey(id)?id:"");}
    private String folderName(String id){
        if(id.isEmpty())return "Без папки";
        return folders.containsKey(id)?Schedule.text(folders.get(id),"name"):newFolderNames.getOrDefault(id,"Без папки");
    }
    private final Map<String,String> newFolderNames=new HashMap<>();
    private void folderPicker(View anchor,java.util.function.Consumer<String> select){
        List<String> labels=new ArrayList<>();List<Runnable> actions=new ArrayList<>();
        labels.add("＋ Создать папку");actions.add(()->editFolder("",select));
        labels.add("Без папки");actions.add(()->select.accept(""));
        for(String id:folders.keySet()){labels.add(folderName(id));actions.add(()->select.accept(id));}
        showPopup(anchor,labels,actions);
    }
    private void folderBar(){
        var scroller=new android.widget.HorizontalScrollView(this);
        scroller.setHorizontalScrollBarEnabled(false);scroller.setClipToPadding(false);
        LinearLayout bar=row();bar.setPadding(0,dp(6),0,dp(8));scroller.addView(bar);
        LinearLayout.LayoutParams space=new LinearLayout.LayoutParams(-1,dp(64));
        content.addView(scroller,space);
        bar.addView(folderChip("Все",!archive&&"*".equals(folderFilter),()->openFolder("*",false)));
        bar.addView(folderChip("Без папки",!archive&&folderFilter.isEmpty(),()->openFolder("",false)));
        for(String id:folders.keySet()){
            TextView chip=folderChip(folderName(id),!archive&&id.equals(folderFilter),()->openFolder(id,false));
            chip.setOnLongClickListener(v->{
                showPopup(chip,java.util.Arrays.asList("Переименовать","Удалить"),java.util.Arrays.asList(
                    ()->editFolder(id),()->confirm("Удалить папку «"+folderName(id)+"»?", ()->{
                        if(folderFilter.equals(id))folderFilter="";
                        roomRef().collection("folders").document(id).delete()
                            .addOnFailureListener(e->tell("Не удалось удалить папку"));
                    })));return true;
            });
            chip.setOnDragListener((v,event)->{
                if(!(event.getLocalState() instanceof DocumentSnapshot note))return false;
                if(event.getAction()==android.view.DragEvent.ACTION_DROP)updateNote(note,"folder",id);
                return true;
            });
            bar.addView(chip);
        }
        bar.addView(folderChip("Архив",archive,()->openFolder("",true)));
        bar.addView(iconButton(R.drawable.ic_add, "Новая папка заметок", () -> editFolder("")),
                new LinearLayout.LayoutParams(dp(44), dp(44)));
        bar.post(()->{for(int i=0;i<bar.getChildCount();i++){View chip=bar.getChildAt(i);
            if(chip.isSelected())scroller.scrollTo(Math.max(0,chip.getLeft()-dp(10)),0);}});
    }

    private TextView folderChip(String label,boolean active,Runnable onClick){
        TextView chip=smallButton(label,active,onClick);chip.setSelected(active);
        chip.setMaxLines(1);chip.setMaxWidth(dp(170));chip.setEllipsize(android.text.TextUtils.TruncateAt.END);
        chip.setBackground(ripple(active?design.accent:design.background,26));return chip;
    }

    private void openFolder(String id,boolean archived){
        folderFilter=id;archive=archived;selectedNotes.clear();render(true);
    }

    private void editFolder(String id){editFolder(id,value->{});}

    private void editFolder(String id,java.util.function.Consumer<String> onSaved){
        EditText name=input("Название папки",40,1);
        if(!id.isEmpty())name.setText(folderName(id));
        customPrompt(id.isEmpty()?"Новая папка":"Переименовать папку",name,id.isEmpty()?"Создать":"Сохранить",window->{
            String value=name.getText().toString().trim();
            if(value.isEmpty()){name.setError("Введите название");return;}
            var collection=roomRef().collection("folders");
            var ref=id.isEmpty()?collection.document():collection.document(id);
            ref.set(Collections.singletonMap("name",value)).addOnSuccessListener(x->{
                newFolderNames.put(ref.getId(),value);window.dismiss();onSaved.accept(ref.getId());
            })
                .addOnFailureListener(e->tell("Не удалось сохранить папку"));
        });
    }
    private View swipe(LinearLayout parent,View card,boolean alarm,Runnable action){
        int pos=parent.indexOfChild(card);android.view.ViewGroup.LayoutParams lp=card.getLayoutParams();parent.removeView(card);
        FrameLayout frame=new FrameLayout(this){
            float x,y,start;boolean dragging;
            @Override public boolean onInterceptTouchEvent(android.view.MotionEvent e){
                if(e.getActionMasked()==0){x=e.getX();y=e.getY();start=card.getTranslationX();dragging=false;}
                if(e.getActionMasked()==2 && Math.abs(e.getX()-x)>dp(12) && Math.abs(e.getX()-x)>Math.abs(e.getY()-y)*1.5){
                    card.animate().cancel();dragging=true;getParent().requestDisallowInterceptTouchEvent(true);return true;}return false;}
            @Override public boolean onTouchEvent(android.view.MotionEvent e){
                if(!dragging)return super.onTouchEvent(e);
                float half=alarm?dp(66):getWidth();
                if(e.getActionMasked()==2)card.setTranslationX(Math.max(-half,Math.min(0,start+e.getX()-x)));
                if(e.getActionMasked()==1||e.getActionMasked()==3){
                    boolean commit=e.getActionMasked()==1&&card.getTranslationX()< -dp(alarm?28:72);
                    var animation=card.animate().translationX(commit?-half:0).setDuration(160);
                    if(commit&&!alarm)animation.withEndAction(action);
                    animation.start();dragging=false;
                }
                return true;}
        };
        parent.addView(frame,pos,lp);
        View actionButton=iconButton(alarm?R.drawable.ic_delete:R.drawable.ic_archive,alarm?"Удалить":"В архив",action);
        FrameLayout.LayoutParams act=new FrameLayout.LayoutParams(dp(50),dp(50),Gravity.END|Gravity.CENTER_VERTICAL);act.rightMargin=dp(12);if(alarm)frame.addView(actionButton,act);
        frame.addView(card,new FrameLayout.LayoutParams(-1,-2));
        return frame;
    }
    private String partner() {
        if (room == null || !(room.get("members") instanceof List<?> members)) return "";
        for (Object member : members) if (!uid.equals(member)) return member.toString();
        return "";
    }

    private void requestRender() {
        if (!visible || root == null) return;
        root.removeCallbacks(redraw);
        root.postOnAnimation(redraw);
    }

    private void requestAlarmRender() {
        if (!visible || alarmList == null) return;
        root.removeCallbacks(redrawAlarms);
        root.postOnAnimation(redrawAlarms);
    }

    private void render(boolean top) {
        if (root == null || isDestroyed()) return;
        root.removeCallbacks(redraw);
        root.removeCallbacks(redrawAlarms);
        alarmCards.clear();
        alarmList = null;
        presetPanel = null;
        nextAlarmPanel = null;
        upcomingCard = null;
        allowNextAlarm = null;
        boolean restoreSearch = noteSearch!=null && noteSearch.hasFocus() && screen.equals("notes") && !top && selectedNotes.isEmpty();
        noteSearch=null;
        int offset = scroll.getScrollY();
        design = new Design(this, preferences);
        root.setBackgroundColor(design.background);
        getWindow().setStatusBarColor(design.background);
        getWindow().setNavigationBarColor(design.surface);
        getWindow().getDecorView().setSystemUiVisibility(design.dark ? 0
                : View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);
        header.removeAllViews();
        content.removeAllViews();
        navigation.removeAllViews();
        content.setPadding(dp(18), dp(18), dp(18), dp(24));
        renderHeader();
        if (issue != null) addText(content, issue, 14, design.muted, false);
        if(screen.equals("settings")&&uid==null){renderSettings();}
        else if (uid == null) {
            if (busy) addText(content, "Подключение…", 16, design.muted, false);
            else if (googleClientId() != 0) {
                heading("Вход в Рядом");
                button(content, "Продолжить с Google", true, this::googleSignIn);
            } else button(content, "Подключиться", true, this::connect);
        } else if (roomId.isEmpty() && !screen.equals("settings")) {
            LinearLayout panel = card(content);
            addText(panel, "Общее пространство", 22, design.text, true);
            addText(panel, "Создайте пространство для группы или введите код приглашения.", 15, design.muted, false);
            if (busy) addText(panel, "Подключение…", 15, design.muted, false);
            else {
                button(panel, "Создать пространство", true, this::createRoom);
                button(panel, "Ввести код", false, this::joinRoom);
                var current = FirebaseAuth.getInstance().getCurrentUser();
                if (current != null && !current.isAnonymous()) {
                    button(panel, "Найти мои группы", false, this::restoreGroups);
                }
            }
        } else if (room == null && !screen.equals("settings")) {
            addText(content, "Загрузка пространства…", 16, design.muted, false);
            button(content, "Обновить", false, this::subscribe);
        } else {
            switch (screen) {
                case "alarms" -> renderAlarms();
                case "notes" -> renderNotes();
                case "settings" -> renderSettings();
                default -> renderToday();
            }
        }
        if(restoreSearch&&noteSearch!=null){noteSearch.requestFocus();noteSearch.setSelection(noteSearch.length());}
        renderNavigation();
        if (top) animateIn(content, 8, 180);
        scroll.post(() -> scroll.scrollTo(0, top ? 0 : offset));
        if(widgetRequest!=null && room!=null)handler.post(this::openFromWidget);
    }

    private void openFromWidget(){
        Intent request=widgetRequest;
        if(request==null||room==null||preferences.getString("nickname","").isEmpty())return;
        String action=request.getStringExtra("widget_action"),target=request.getStringExtra("widget_target");
        if(action==null||target==null||!roomId.equals(request.getStringExtra("widget_room"))){
            widgetRequest=null;return;
        }
        if("photo".equals(action)){
            for(DocumentSnapshot note:notes)if(target.equals(note.getId())){
                widgetRequest=null;
                String photo=Schedule.text(note,"image");
                if(photo.isEmpty())tell("В заметке больше нет фото");else openNotePhoto(photo);
                return;
            }
            if(widgetNotesLoaded){widgetRequest=null;tell("Заметка с фото недоступна");}
            return;
        }
        if(!target.isEmpty()&&!folders.containsKey(target)){
            if(!widgetFoldersLoaded)return;
            if(!"new".equals(action)){widgetRequest=null;tell("Папка больше недоступна");return;}
            target="";
        }
        widgetRequest=null;
        screen="notes";openFolder(target,false);
        if("new".equals(action)){
            widgetPickPhoto=request.getBooleanExtra("widget_photo",false);
            editNote(null,false,null);
        }
    }

    private void renderHeader() {
        LinearLayout row = row();
        row.setPadding(dp(17), dp(9), dp(17), dp(10));
        TextView brand = text("Рядом", 23, design.text, true);
        brand.setTypeface(design.title);
        brand.setMaxLines(1);
        brand.setAutoSizeTextTypeUniformWithConfiguration(14, 23, 1, android.util.TypedValue.COMPLEX_UNIT_SP);

        ImageView logo=new ImageView(this);logo.setImageResource(R.drawable.ic_brand);logo.setImageTintList(ColorStateList.valueOf(design.text));
        row.addView(logo,new LinearLayout.LayoutParams(dp(39),dp(23)));
        row.addView(brand, new LinearLayout.LayoutParams(0, dp(44), 1));
        brand.setGravity(Gravity.CENTER_VERTICAL);
        if (uid != null && members().size() > 1 && !selectionActive()) {
            TextView wake = smallButton("Разбудить", false, this::showWakePicker);
            wake.setBackground(ripple(design.surface, 24));
            var bell = getDrawable(R.drawable.ic_wake);
            bell.setTint(design.accent);
            bell.setBounds(0, 0, dp(19), dp(19));
            wake.setCompoundDrawables(bell, null, null, null);
            wake.setCompoundDrawablePadding(dp(6));
            LinearLayout.LayoutParams size = new LinearLayout.LayoutParams(-2, -2);
            size.setMarginEnd(dp(8));
            row.addView(wake, size);
        }
        if (uid != null) {
            var image = photoBitmap(preferences.getString("profilePhoto", profilePhoto(uid)));
            View profile;
            if (image == null) {
                TextView avatar = smallButton(profileAvatar(uid), false, this::profileEditor);
                avatar.setPadding(0, 0, 0, 0);
                avatar.setTextSize(17);
                avatar.setContentDescription("Мой профиль");
                avatar.setBackground(ripple(design.soft, 24));
                profile = avatar;
            } else profile = avatarView(image, "Мой профиль", this::profileEditor);
            row.addView(profile, new LinearLayout.LayoutParams(dp(44), dp(44)));
        }
        header.addView(row);
        View divider=new View(this);divider.setBackgroundColor(design.line);
        LinearLayout.LayoutParams line=new LinearLayout.LayoutParams(-1,dp(1));line.setMargins(dp(17),0,dp(17),0);header.addView(divider,line);
    }

    private void renderNavigation() {
        navigation.setBackgroundColor(design.background);
        navigation.setPadding(dp(6), dp(6), dp(6), dp(6));
        if (selectionActive()) {
            renderSelectionBar();
            return;
        }
        for (int i = 0; i < SECTIONS.length; i++) {
            String item = SECTIONS[i];
            boolean selected = screen.equals(item);
            LinearLayout tile = column();
            tile.setGravity(Gravity.CENTER);
            tile.setMinimumHeight(dp(52));
            tile.setBackground(ripple(selected ? design.soft : design.background, 16));
            tile.setContentDescription(LABELS[i]);
            tile.setSelected(selected);
            tile.setFocusable(true);
            pressMotion(tile);
            tile.setOnClickListener(view -> {
                if (selected) { scroll.smoothScrollTo(0, 0); return; }
                screen = item; selectedAlarms.clear(); selectedNotes.clear(); render(true);
            });
            int color = selected ? design.accent : design.muted;
            ImageView icon = new ImageView(this);
            icon.setImageResource(ICONS[i]);
            icon.setImageTintList(ColorStateList.valueOf(color));
            tile.addView(icon, new LinearLayout.LayoutParams(dp(24), dp(24)));
            TextView caption = text(LABELS[i], 11, color, true);
            caption.setAutoSizeTextTypeUniformWithConfiguration(9, 11, 1, android.util.TypedValue.COMPLEX_UNIT_SP);
            caption.setMaxLines(1);
            caption.setGravity(Gravity.CENTER);
            tile.addView(caption);
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0, -1, 1);
            params.setMarginEnd(dp(2));
            navigation.addView(tile, params);
        }
    }

    private boolean selectionActive() {
        return screen.equals("alarms") ? !selectedAlarms.isEmpty()
                : screen.equals("notes") && !selectedNotes.isEmpty();
    }

    private void renderSelectionBar() {
        navigation.setGravity(Gravity.CENTER);
        if (screen.equals("alarms")) {
            ImageView delete = iconButton(R.drawable.ic_delete, "Удалить выбранные будильники", this::deleteSelectedAlarms);
            delete.setImageTintList(ColorStateList.valueOf(design.danger));
            navigation.addView(delete, new LinearLayout.LayoutParams(dp(56), dp(54)));
        } else {
            actionInBar("Действия", this::noteSelectionActions);
            ImageView delete = iconButton(R.drawable.ic_delete, "Удалить выбранные заметки", this::deleteSelectedNotes);
            delete.setImageTintList(ColorStateList.valueOf(design.danger));
            navigation.addView(delete, new LinearLayout.LayoutParams(dp(54), dp(50)));
        }
    }

    private void noteSelectionActions() {
        List<String> labels = new ArrayList<>();
        List<Runnable> actions = new ArrayList<>();
        labels.add("Переместить в папку");
        actions.add(()->{
            List<String> names=new ArrayList<>(); List<Runnable> moves=new ArrayList<>();
            names.add("＋ Создать папку");moves.add(()->editFolder("",id->updateSelectedNotes("folder",id)));
            names.add("Без папки");moves.add(()->updateSelectedNotes("folder",""));
            for(String id:folders.keySet()){names.add(folderName(id));moves.add(()->updateSelectedNotes("folder",id));}
            showPopup("Переместить в папку",names,moves);
        });

        boolean allPinned = notes.stream().filter(note -> selectedNotes.contains(note.getId()))
                .allMatch(note -> flag(note, "pinned"));
        labels.add(archive ? "Вернуть из архива" : "В архив");
        actions.add(() -> updateSelectedNotes("archived", !archive));
        labels.add(allPinned ? "Открепить" : "Закрепить");
        actions.add(() -> updateSelectedNotes("pinned", !allPinned));
        labels.add("Отметить выполненными");
        actions.add(() -> updateSelectedNotes("done", true));
        if (selectedNotes.size() == 1) {
            String id = selectedNotes.iterator().next();
            for (DocumentSnapshot note : notes) if (note.getId().equals(id)) {
                labels.add("Сделать копию");
                actions.add(() -> { selectedNotes.clear(); render(false); editNote(note, true, null); });
                break;
            }
        }
        showPopup("Действия с заметками", labels, actions);
    }

    private void actionInBar(String label, Runnable action) {
        TextView button = smallButton(label, false, action);
        LinearLayout.LayoutParams size = new LinearLayout.LayoutParams(0, dp(48), 1);
        size.setMargins(dp(4), dp(2), dp(4), dp(2));
        navigation.addView(button, size);
    }

    private void selectionHeader(int count, Runnable selectAll, Runnable close) {
        LinearLayout bar = row();
        TextView label = text("Выбрано: " + count, 21, design.text, true);
        label.setGravity(Gravity.CENTER_VERTICAL);
        bar.addView(label, new LinearLayout.LayoutParams(0, dp(54), 1));
        ImageView all = iconButton(R.drawable.ic_select_all, "Выбрать все", selectAll);
        bar.addView(all, new LinearLayout.LayoutParams(dp(48), dp(48)));
        ImageView cancel = iconButton(R.drawable.ic_close, "Снять выделение", close);
        LinearLayout.LayoutParams cancelSize = new LinearLayout.LayoutParams(dp(48), dp(48));
        cancelSize.leftMargin = dp(10);
        bar.addView(cancel, cancelSize);
        content.addView(bar);
    }

    private void deleteSelectedAlarms() {
        if (selectedAlarms.isEmpty()) return;
        List<String> ids = new ArrayList<>(selectedAlarms);
        String group = roomId;
        confirm("Удалить выбранные будильники?", () -> {
            if (!group.equals(roomId)) return;
            selectedAlarms.clear();
            render(false);
            com.google.firebase.firestore.WriteBatch batch = database.batch();
            int count = 0;
            for (String id : ids) {
                if (Schedule.LEGACY.equals(id)) batch.update(roomRef(), "alarmAt", 0L,
                        "alarmVersion", UUID.randomUUID().toString());
                else batch.delete(roomRef().collection("schedules").document(id));
                if (++count == 200) {
                    batch.commit().addOnFailureListener(error -> tell("Не удалось удалить часть будильников."));
                    batch = database.batch();
                    count = 0;
                }
            }
            if (count > 0) batch.commit().addOnFailureListener(error -> tell("Не удалось удалить будильники."));
        });
    }

    private void deleteSelectedNotes() {
        if (selectedNotes.isEmpty()) return;
        List<String> ids = new ArrayList<>(selectedNotes);
        String group = roomId;
        confirm("Удалить выбранные заметки?", () -> {
            if (!group.equals(roomId)) return;
            selectedNotes.clear();
            render(false);
            com.google.firebase.firestore.WriteBatch batch = database.batch();
            int count = 0;
            for (String id : ids) {
                batch.delete(roomRef().collection("notes").document(id));
                if (++count == 200) {
                    batch.commit().addOnFailureListener(error -> tell("Не удалось удалить часть заметок."));
                    batch = database.batch(); count = 0;
                }
            }
            if (count > 0) batch.commit().addOnFailureListener(error -> tell("Не удалось удалить заметки."));
        });
    }

    private void updateSelectedNotes(String field, Object value) {
        List<String> ids = new ArrayList<>(selectedNotes);
        selectedNotes.clear();
        render(false);
        com.google.firebase.firestore.WriteBatch batch = database.batch();
        int count = 0;
        for (String id : ids) {
            batch.update(roomRef().collection("notes").document(id), field, value,
                    "updated", FieldValue.serverTimestamp());
            if (++count == 200) {
                batch.commit().addOnFailureListener(error -> tell("Не удалось обновить часть заметок."));
                batch = database.batch(); count = 0;
            }
        }
        if (count > 0) batch.commit().addOnFailureListener(error -> tell("Не удалось обновить заметки."));
    }

    private void renderToday() {
        displayedToday = LocalDate.now();
        String date = displayedToday.format(DateTimeFormatter.ofPattern("EEEE, d MMMM", RU));
        addText(content, capitalize(date), 13, design.muted, false);
        heading("Сегодня");
        if (room.getMetadata().isFromCache()) addText(content, "Офлайн · сохранённые данные", 12, design.muted, false);

        displayedRinging = AlarmSound.ringing();
        if (displayedRinging) {
            LinearLayout ringing = card(content);
            addText(ringing, "Будильник звонит", 17, design.text, true);
            button(ringing, "Выключить звук", true, () -> {
                AlarmSound.dismiss(this);
                requestRender();
            });
            if (AlarmSound.canSnooze()) button(ringing, "Отложить на " + preferences.getInt("snoozeMinutes", 5) + " мин", false, () -> {
                AlarmSound.defer(this);
                requestRender();
            });
        }
        nextAlarmPanel = column();
        content.addView(nextAlarmPanel);
        section("Будильники", "Добавить будильник", () -> editAlarm(null));
        addAlarmList();
        refreshAlarmViews();
        section("Общие заметки", "Добавить заметку", () -> editNote(null, false, null));
        LocalDate today = displayedToday;
        long from = today.atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli();
        long to = today.plusDays(1).atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli();
        List<DocumentSnapshot> due = notes.stream().filter(note -> !flag(note, "archived")
                && Schedule.number(note, "dueAt") >= from && Schedule.number(note, "dueAt") < to)
                .sorted(Comparator.comparingLong(note -> Schedule.number(note, "dueAt")))
                .collect(java.util.stream.Collectors.toList());
        if (due.isEmpty()) {
            due = notes.stream().filter(note -> !flag(note, "archived") && !flag(note, "pinned"))
                    .limit(3).collect(java.util.stream.Collectors.toList());
        }
        if (due.isEmpty()) addText(content, "Заметок пока нет", 14, design.muted, false);
        for (DocumentSnapshot note : due) noteCard(content, note, false);
        notes.stream().filter(note -> flag(note, "pinned") && !flag(note, "archived")).findFirst().ifPresent(note -> {
            section("Закреплённое", "", null);
            noteCard(content, note, false);
        });
    }

    private void renderAlarms() {
        if (selectedAlarms.isEmpty()) addHeading("Будильники", "Добавить будильник", () -> editAlarm(null));
        else selectionHeader(selectedAlarms.size(), () -> {
            selectedAlarms.clear();
            for (Schedule alarm : visibleAlarms()) selectedAlarms.add(alarm.id());
            render(false);
        }, () -> { selectedAlarms.clear(); render(false); });
        LinearLayout tabs = row();
        tabs.setPadding(dp(4), dp(4), dp(4), dp(4));
        tabs.setBackground(shape(design.surface, 17, 0));
        String[] names = {"Общие", "Мои", members().size()==2 ? profileName(partner()) : personFilter.isEmpty() ? "Участники ▾" : profileName(personFilter) + " ▾"};
        for (int i = 0; i < names.length; i++) {
            int index = i;
            TextView tab = text(names[i], 13, i == alarmFilter ? design.surface : design.muted, true);
            tab.setMaxLines(1); tab.setEllipsize(android.text.TextUtils.TruncateAt.END); tab.setGravity(Gravity.CENTER);
            tab.setMinHeight(dp(44));
            tab.setBackground(ripple(i == alarmFilter ? design.accent : design.surface, 14));
            pressMotion(tab);
            tab.setOnClickListener(view -> {
                if (index == 2 && members().size() > 2) { pickMember(tab); return; }
                if (index == 2) personFilter = partner();
                alarmFilter = index; selectedAlarms.clear(); render(false);
                animateIn(alarmList, 5, 145);
            });
            LinearLayout.LayoutParams size = new LinearLayout.LayoutParams(0, dp(46), 1);
            size.setMargins(dp(1), 0, dp(1), 0);
            tabs.addView(tab, size);
        }
        content.addView(tabs);
        if (selectedAlarms.isEmpty()) {
            presetPanel = column();
            presetPanel.setPadding(0, dp(14), 0, dp(8));
            content.addView(presetPanel);
        }
        if (!preferences.getBoolean("allowAlarms", false) || !AlarmReceiver.canSchedule(this)) {
            content.addView(smallButton("Разрешить звонки на телефоне", false, () -> alarmPermission(true)));
        }
        String[] filters={"Все будильники","Включённые","Выключенные"};
        TextView filter=smallButton(filters[alarmVisibility]+" ▾",false,()->{});
        filter.setOnClickListener(view->showPopup(filter,java.util.Arrays.asList(filters),java.util.Arrays.asList(
            ()->setAlarmVisibility(0),()->setAlarmVisibility(1),()->setAlarmVisibility(2))));
        filter.setBackground(ripple(design.background, 12));
        filter.setPadding(0, 0, dp(12), 0);
        content.addView(filter);
        addAlarmList();
        refreshAlarmViews();
    }

    private void showWakePicker() {
        LinearLayout list = column();
        String group = roomId;
        android.app.Dialog picker = customPrompt("Кого разбудить?", list, null, null);
        for (String id : members()) {
            if (id.equals(uid)) continue;
            LinearLayout item = row();
            item.setPadding(0, dp(8), 0, dp(8));
            addMemberAvatar(item, id);
            LinearLayout details = column();
            details.setPadding(0, 0, dp(6), 0);
            addText(details, profileName(id), 15, design.text, true);
            DocumentSnapshot profile = profiles.get(id);
            if (profile != null) {
                String zone = Schedule.text(profile, "zone");
                long now = System.currentTimeMillis();
                String offset = Schedule.utcOffset(now, zone);
                if (!"—".equals(offset)) {
                    String local = Instant.ofEpochMilli(now).atZone(ZoneId.of(zone)).format(DateTimeFormatter.ofPattern("HH:mm", RU));
                    addText(details, local + " · " + offset, 12, design.muted, false);
                }
            }
            item.addView(details, new LinearLayout.LayoutParams(0, -2, 1));
            TextView trigger = smallButton("Разбудить", true, () -> {
                picker.dismiss();
                if (group.equals(roomId) && members().contains(id)) sendWake(id);
                else tell("Участник больше недоступен.");
            });
            trigger.setContentDescription("Разбудить · " + profileName(id));
            trigger.setBackground(ripple(design.accent, 24));
            trigger.setEnabled(!sendingWake.contains(id));
            var config = getResources().getConfiguration();
            if (config.screenWidthDp < 360 || config.fontScale > 1.2f) {
                list.addView(item);
                LinearLayout.LayoutParams size = new LinearLayout.LayoutParams(-1, -2);
                size.bottomMargin = dp(10);
                list.addView(trigger, size);
            } else {
                item.addView(trigger, new LinearLayout.LayoutParams(-2, -2));
                list.addView(item);
            }
        }
    }

    private void sendWake(String recipient) {
        if (uid.equals(recipient) || !members().contains(recipient) || !sendingWake.add(recipient)) return;
        String name = profileName(recipient);
        WakeRequest.send(roomRef(), uid, recipient).addOnCompleteListener(result -> {
            sendingWake.remove(recipient);
            tell(result.isSuccessful() ? "Сигнал отправлен · " + name : "Не удалось отправить сигнал. Проверьте сеть или повторите через 15 секунд.");
        });
    }

    private String presetTarget() {
        return alarmFilter == 0 ? "both" : alarmFilter == 1 ? uid : personFilter;
    }

    private void renderPresets(List<Schedule> all, long now) {
        presetPanel.removeAllViews();
        String target = presetTarget();
        if (target.isEmpty() || (!"both".equals(target) && !members().contains(target))) return;
        List<Schedule> eligible = presetAlarms(all, target);
        List<AlarmPreset> presets = new ArrayList<>();
        for (AlarmPreset preset : alarmPresets.values()) if (target.equals(preset.target())) presets.add(preset);
        presets.sort(Comparator.comparing(AlarmPreset::name, java.text.Collator.getInstance(RU)));
        LinearLayout tools = row();
        tools.addView(text("Папки будильников", 16, design.text, true), new LinearLayout.LayoutParams(0, -2, 1));
        tools.addView(iconButton(R.drawable.ic_add, "Новая папка будильников", () -> editPreset(null, target)),
                new LinearLayout.LayoutParams(dp(42), dp(42)));
        presetPanel.addView(tools);
        for (AlarmPreset preset : presets) {
            List<Schedule> linked = new ArrayList<>();
            for (Schedule alarm : eligible) if (preset.alarmIds().contains(alarm.id())) linked.add(alarm);
            int active = (int) linked.stream().filter(alarm -> alarm.activeAt(now)).count();
            LinearLayout panel = card(presetPanel);
            LinearLayout row = row();
            panel.addView(row);
            ImageView folder = new ImageView(this);
            folder.setImageResource(R.drawable.ic_folder);
            folder.setImageTintList(ColorStateList.valueOf(design.accent));
            LinearLayout.LayoutParams iconSize = new LinearLayout.LayoutParams(dp(24), dp(24));
            iconSize.setMarginEnd(dp(12));
            row.addView(folder, iconSize);
            LinearLayout summary = column();
            row.addView(summary, new LinearLayout.LayoutParams(0, -2, 1));
            String detail = active + " из " + linked.size() + " включено";
            addText(summary, preset.name(), 16, design.text, true);
            addText(summary, detail, 13, design.muted, false);
            row.setOnClickListener(view -> editPreset(preset, target));
            row.setFocusable(true);
            row.setContentDescription("Изменить папку «" + preset.name() + "»");
            Switch control = styledSwitch();
            control.setContentDescription("Папка «" + preset.name() + "»");
            control.setChecked(!linked.isEmpty() && active == linked.size());
            control.setEnabled(!linked.isEmpty() && !applyingPresets.contains(preset.id()));
            control.setMinHeight(dp(44));
            control.setOnCheckedChangeListener((view, enabled) -> {
                if (!applyingPresets.add(preset.id())) return;
                control.setEnabled(false);
                AlarmPreset.apply(roomRef(), preset.id(), uid, enabled).addOnCompleteListener(result -> {
                    applyingPresets.remove(preset.id());
                    requestAlarmRender();
                    if (!result.isSuccessful()) tell("Не удалось переключить папку. Проверьте сеть.");
                    else if (result.getResult() == 0) tell("В папке больше нет доступных будильников.");
                });
            });
            row.addView(control, new LinearLayout.LayoutParams(-2, -2));
        }
    }

    private List<Schedule> presetAlarms(List<Schedule> source, String target) {
        List<Schedule> eligible = new ArrayList<>();
        List<String> people = members();
        for (Schedule alarm : source) {
            if (!Schedule.LEGACY.equals(alarm.id()) && target.equals(AlarmPreset.targetOf(alarm, people))) eligible.add(alarm);
        }
        eligible.sort(Comparator.comparing(alarm -> Design.formatTime(alarm.at())));
        return eligible;
    }

    private void editPreset(AlarmPreset preset, String target) {
        LinearLayout body = column();
        EditText name = input("Название папки", 40, 1);
        if (preset != null) name.setText(preset.name());
        body.addView(name);
        addText(body, "Выберите будильники для папки. Они останутся в основном списке.", 13, design.muted, false);
        LinearLayout choices = column();
        Map<String, CheckBox> controls = new LinkedHashMap<>();
        for (Schedule alarm : presetAlarms(allAlarms(), target)) {
            CheckBox check = checkbox(Design.formatTime(alarm.at()) + "  ·  " + alarm.title(),
                    preset != null && preset.alarmIds().contains(alarm.id()));
            choices.addView(check);
            controls.put(alarm.id(), check);
        }
        if (controls.isEmpty()) addText(choices, "В этом разделе пока нет будильников.", 13, design.muted, false);
        body.addView(choices);
        var collection = roomRef().collection("alarmPresets");
        var editor = customPrompt(preset == null ? "Новая папка будильников" : "Папка будильников", body, "Сохранить", window -> {
            String title = name.getText().toString().trim();
            if (title.isEmpty()) { name.setError("Введите название"); return; }
            List<String> ids = new ArrayList<>();
            for (var entry : controls.entrySet()) if (entry.getValue().isChecked()) ids.add(entry.getKey());
            if (ids.size() > AlarmPreset.LIMIT) { tell("До 50 будильников в папке."); return; }
            var reference = preset == null ? collection.document() : collection.document(preset.id());
            var fields = new AlarmPreset(reference.getId(), title, target, ids).fields();
            var write = preset == null ? reference.set(fields) : reference.update(fields);
            write.addOnFailureListener(error -> tell("Не удалось сохранить папку."));
            window.dismiss();
        });
        if (preset != null) button(body, "Удалить папку", false, () -> {
            customPrompt("Удалить папку?", text("Будильники останутся в списке.", 15, design.text, false),
                    "Удалить", notice -> collection.document(preset.id()).delete().addOnSuccessListener(result -> {
                        notice.dismiss();
                        editor.dismiss();
                    }).addOnFailureListener(error -> tell("Не удалось удалить папку.")));
        });
    }

    private void setAlarmVisibility(int value){
        if (alarmVisibility == value && selectedAlarms.isEmpty()) return;
        alarmVisibility=value;selectedAlarms.clear();render(false);
        animateIn(alarmList, 5, 145);
    }

    private List<Schedule> visibleAlarms() {
        return visibleAlarms(allAlarms());
    }

    private List<Schedule> visibleAlarms(List<Schedule> all) {
        all.removeIf(alarm -> alarmFilter == 0 ? !"both".equals(alarm.target())
                : alarmFilter == 1 ? !mine(alarm) : !(other(alarm) && (personFilter.isEmpty() || resolved(alarm).equals(personFilter))));
        all.removeIf(alarm -> alarmVisibility != 0 && alarm.enabled() != (alarmVisibility == 1));
        return all;
    }

    private void addAlarmList() {
        alarmList = column();
        content.addView(alarmList);
        emptyAlarmList = addText(alarmList, "Здесь пока нет будильников", 14, design.muted, false);
        emptyAlarmList.setVisibility(View.GONE);
    }

    private void refreshAlarmViews() {
        if (alarmList == null) return;
        if (nextAlarmPanel != null && displayedRinging != AlarmSound.ringing()) {
            requestRender();
            return;
        }
        long now = System.currentTimeMillis();
        ZoneId zone = ZoneId.systemDefault();
        List<Schedule> all = allAlarms();
        if (presetPanel != null) renderPresets(all, now);
        if (nextAlarmPanel != null) {
            all.removeIf(alarm -> !"both".equals(alarm.target()) && !mine(alarm));
            refreshUpcomingAlarm(all, now);
        } else {
            visibleAlarms(all);
        }
        all.sort(Comparator.comparingInt(alarm ->
                Instant.ofEpochMilli(alarm.at()).atZone(zone).toLocalTime().toSecondOfDay() / 60));
        if (nextAlarmPanel != null && all.size() > 3) all = all.subList(0, 3);

        Set<String> ids = new LinkedHashSet<>();
        for (Schedule alarm : all) ids.add(alarm.id());
        alarmCards.entrySet().removeIf(entry -> {
            if (ids.contains(entry.getKey())) return false;
            alarmList.removeView(entry.getValue().view);
            return true;
        });
        int index = 1;
        for (Schedule alarm : all) {
            AlarmCard card = alarmCards.get(alarm.id());
            if (card == null) {
                card = new AlarmCard(alarmList, alarm, false);
                alarmCards.put(alarm.id(), card);
            }
            if (alarmList.indexOfChild(card.view) != index) {
                alarmList.removeView(card.view);
                alarmList.addView(card.view, index);
            }
            card.bind(alarm, now, true);
            index++;
        }
        emptyAlarmList.setVisibility(nextAlarmPanel == null && schedulesLoaded && all.isEmpty() ? View.VISIBLE : View.GONE);
    }

    private void refreshUpcomingAlarm(List<Schedule> all, long now) {
        Schedule upcoming = null;
        long earliest = Long.MAX_VALUE;
        for (Schedule alarm : all) {
            long time = alarm.next(now);
            if (time > 0 && time < earliest) {
                earliest = time;
                upcoming = alarm;
            }
        }
        boolean replace = nextAlarmPanel.getChildCount() == 0
                || !Objects.equals(upcoming == null ? null : upcoming.id(),
                        upcomingCard == null ? null : upcomingCard.alarm.id());
        if (replace) {
            boolean animate = nextAlarmPanel.getChildCount() > 0;
            nextAlarmPanel.removeAllViews();
            upcomingCard = null;
            allowNextAlarm = null;
            if (upcoming == null) {
                LinearLayout panel = card(nextAlarmPanel);
                addText(panel, "Ближайший будильник", 18, design.text, true);
                addText(panel, "На ближайшее время ничего не запланировано", 14, design.muted, false);
                button(panel, "Поставить будильник", true, () -> editAlarm(null));
            } else {
                upcomingCard = new AlarmCard(nextAlarmPanel, upcoming, true);
                allowNextAlarm = smallButton("Разрешить будильник на этом телефоне", false,
                        () -> alarmPermission(true));
                allowNextAlarm.getLayoutParams().width = -1;
                nextAlarmPanel.addView(allowNextAlarm);
            }
            if (animate) animateIn(nextAlarmPanel, 5, 145);
        }
        if (upcomingCard != null) {
            upcomingCard.bind(upcoming, now, false);
            boolean allowed = preferences.getBoolean("allowAlarms", false) && AlarmReceiver.canSchedule(this);
            allowNextAlarm.setVisibility(allowed ? View.GONE : View.VISIBLE);
        }
    }

    private List<Schedule> allAlarms() {
        Map<String, Schedule> all = new LinkedHashMap<>();
        for (Schedule alarm : alarms) all.put(alarm.id(), alarm);
        all.putAll(pendingAlarms);
        if (room != null && legacyMigrationId == null) {
            Schedule legacy = Schedule.legacy(room);
            if (legacy != null) all.put(legacy.id(), legacy);
        }
        return all.values().stream()
                .map(alarm -> LocalAlarms.isDismissed(this, alarm) ? alarm.disabledLocally() : alarm)
                .collect(java.util.stream.Collectors.toCollection(ArrayList::new));
    }

    private void refreshSharedAlarms() {
        if (room == null || (!localSchedulesReady && pendingAlarms.isEmpty())) return;
        List<Schedule> local = allAlarms().stream()
                .filter(alarm -> RoomSync.ringsFor(room, alarm, uid))
                .collect(java.util.stream.Collectors.toList());
        LocalAlarms.updateShared(this, roomId, local);
    }

    private boolean mine(Schedule alarm) {
        return uid.equals(resolved(alarm));
    }

    private boolean other(Schedule alarm) {
        return !"both".equals(alarm.target()) && !mine(alarm);
    }

    private final class AlarmCard {
        private final View view;
        private final LinearLayout timeRow;
        private final TextView time, subtitle, recipient;
        private final CalendarDial dial;
        private final FrameLayout track;
        private final View thumb;
        private final int activeColor;
        private Schedule alarm;
        private long displayedTime = Long.MIN_VALUE;

        AlarmCard(LinearLayout parent, Schedule initial, boolean hero) {
            boolean selected = !hero && selectedAlarms.contains(initial.id());
            LinearLayout card = row();
            int padding = dp(hero ? 20 : 16);
            card.setPadding(padding, padding, padding, padding);
            card.setBackground(shape(selected ? design.soft : hero ? design.hero : design.surface,
                    design.radius, selected ? design.accent : hero ? 0 : design.line));
            LinearLayout.LayoutParams placement = new LinearLayout.LayoutParams(-1, -2);
            placement.topMargin = dp(12);
            parent.addView(card, placement);
            card.setOnClickListener(v -> {
                if (!hero && "alarms".equals(screen) && !selectedAlarms.isEmpty()) toggleAlarmSelection(alarm.id());
                else editAlarm(alarm);
            });
            if (!hero && "alarms".equals(screen)) {
                card.setOnLongClickListener(v -> { toggleAlarmSelection(alarm.id()); return true; });
            }
            card.setFocusable(true);
            LinearLayout info = column();
            card.addView(info, new LinearLayout.LayoutParams(0, -2, 1));
            activeColor = hero ? design.heroText : design.text;
            if (hero) addText(info, "Ближайший будильник", 14, design.heroText, true);
            dial = hero ? new CalendarDial(initial.at()) : null;
            timeRow = row();
            info.addView(timeRow, new LinearLayout.LayoutParams(-1, -2));
            time = text("", hero ? 64 : 32, activeColor, false);
            time.setTypeface(design.clock);
            time.setLetterSpacing(-.04f);
            time.setIncludeFontPadding(false);
            time.setMaxLines(1);
            time.setAutoSizeTextTypeUniformWithConfiguration(20, hero ? 64 : 32, 1,
                    android.util.TypedValue.COMPLEX_UNIT_SP);
            timeRow.addView(time, new LinearLayout.LayoutParams(0, -2, hero ? 2 : 1.5f));
            if (hero) timeRow.addView(dial, new LinearLayout.LayoutParams(dp(78), dp(78)));
            subtitle = addText(info, "", hero ? 14 : 13, hero ? design.heroText : design.muted, false);
            if (hero) {
                View line = new View(MainActivity.this);
                line.setBackgroundColor(design.heroText);
                line.setAlpha(.18f);
                LinearLayout.LayoutParams lineSize = new LinearLayout.LayoutParams(-1, dp(1));
                lineSize.setMargins(0, dp(14), 0, dp(10));
                info.addView(line, lineSize);
                recipient = addText(info, "", 12, design.heroText, true);
            } else recipient = null;

            if (!hero && !selectedAlarms.isEmpty()) {
                TextView mark = text(selected ? "✓" : "", 23, design.accent, true);
                mark.setGravity(Gravity.CENTER);
                mark.setBackground(shape(selected ? design.surface : design.background, 18, design.accent));
                card.addView(mark, new LinearLayout.LayoutParams(dp(38), dp(38)));
            }
            if (!hero && selectedAlarms.isEmpty()) {
                track = new FrameLayout(MainActivity.this);
                track.setFocusable(true);
                track.setAccessibilityDelegate(new View.AccessibilityDelegate() {
                    @Override public void onInitializeAccessibilityNodeInfo(View host, AccessibilityNodeInfo info) {
                        super.onInitializeAccessibilityNodeInfo(host, info);
                        info.setClassName(Switch.class.getName());
                        info.setCheckable(true);
                        info.setChecked(alarm != null && alarm.enabled());
                    }
                });
                thumb = new View(MainActivity.this);
                thumb.setBackground(shape(design.dark ? 0xff151518 : 0xffffffff, 20, 0));
                FrameLayout.LayoutParams thumbSize = new FrameLayout.LayoutParams(dp(26), dp(26),
                        Gravity.LEFT | Gravity.CENTER_VERTICAL);
                thumbSize.leftMargin = dp(3);
                track.addView(thumb, thumbSize);
                track.setOnClickListener(v -> toggleAlarm(alarm, changed ->
                        bind(changed, System.currentTimeMillis(), true)));
                LinearLayout.LayoutParams trackSize = new LinearLayout.LayoutParams(dp(54), dp(44));
                trackSize.leftMargin = dp(12);
                card.addView(track, trackSize);
            } else {
                track = null;
                thumb = null;
            }
            if (!hero && "alarms".equals(screen) && selectedAlarms.isEmpty()) {
                view = swipe(parent, card, true, () -> {
                    selectedAlarms.add(alarm.id());
                    render(false);
                    deleteSelectedAlarms();
                });
            } else {
                view = card;
            }
            bind(initial, System.currentTimeMillis(), false);
        }

        void bind(Schedule updated, long now, boolean animate) {
            Schedule previous = alarm;
            alarm = updated;
            boolean stateChanged = previous == null || previous.enabled() != updated.enabled();
            if (stateChanged) time.setTextColor(updated.enabled() ? activeColor : design.muted);
            long next = updated.next(now);
            long shown = next > 0 ? next : updated.at();
            if (shown != displayedTime || previous == null || !resolved(previous).equals(resolved(updated))) {
                displayedTime = shown;
                time.setText(Design.formatTime(shown));
                if (dial != null) {
                    dial.showTime(shown);
                    List<String> people = "both".equals(updated.target()) ? members() : Collections.singletonList(resolved(updated));
                    List<String> labels = new ArrayList<>();
                    for (String id : people) {
                        String name = uid.equals(id) ? "Вы" : profileName(id);
                        labels.add(name + "  " + alarmOffset(id, shown));
                    }
                    recipient.setText(String.join("     ", labels));
                } else {
                    if (timeRow.getChildCount() > 1) timeRow.removeViewAt(1);
                    addAlarmZones(timeRow, updated, shown);
                }
            }
            String description = next > 0 ? remaining(next) : updated.days() == 0 ? "Однократно" : dayNames(updated.days());
            String label = description + "  ·  " + updated.title();
            if (!label.contentEquals(subtitle.getText())) subtitle.setText(label);

            if (track == null) return;
            if (stateChanged || !updated.title().equals(previous.title())) {
                track.setContentDescription((updated.enabled() ? "Выключить" : "Включить") + " будильник " + updated.title());
            }
            if (stateChanged) {
                int color = updated.enabled() ? design.accent : design.dark ? 0xff57575f : 0xffcccccc;
                track.setBackground(new android.graphics.drawable.InsetDrawable(shape(color, 16, 0), 0, dp(6), 0, dp(6)));
                float destination = updated.enabled() ? dp(22) : 0;
                thumb.animate().cancel();
                if (animate && ValueAnimator.areAnimatorsEnabled()) {
                    thumb.animate().translationX(destination).setDuration(145)
                            .setInterpolator(new android.view.animation.DecelerateInterpolator()).start();
                } else {
                    thumb.setTranslationX(destination);
                }
            }
        }
    }

    private String alarmOffset(String person, long time) {
        DocumentSnapshot profile = profiles.get(person);
        String zone = uid.equals(person) ? ZoneId.systemDefault().getId()
                : profile == null ? "" : Schedule.text(profile, "zone");
        return Schedule.utcOffset(time, zone);
    }

    private void addAlarmZones(LinearLayout row, Schedule alarm, long time) {
        List<String> recipients = "both".equals(alarm.target()) ? members() : Collections.singletonList(resolved(alarm));
        LinearLayout zones = column();
        LinearLayout.LayoutParams placement = new LinearLayout.LayoutParams(0, -2, 2);
        placement.setMarginStart(dp(6));
        row.addView(zones, placement);
        for (String person : recipients) {
            LinearLayout entry = row();
            zones.addView(entry, new LinearLayout.LayoutParams(-1, -2));
            TextView name = text(uid.equals(person) ? "Вы" : profileName(person), 11, design.muted, false);
            name.setMaxLines(2);
            name.setEllipsize(android.text.TextUtils.TruncateAt.END);
            entry.addView(name, new LinearLayout.LayoutParams(0, -2, 1));
            TextView offset = text(alarmOffset(person, time), 11, design.muted, true);
            offset.setMaxLines(1);
            offset.setPadding(dp(3), dp(2), 0, dp(2));
            entry.addView(offset, new LinearLayout.LayoutParams(-2, -2));
        }
    }

    private void toggleAlarmSelection(String id) {
        if (!selectedAlarms.add(id)) selectedAlarms.remove(id);
        render(false);
    }

    private void editAlarm(Schedule original) {
        ZoneId zone = original == null ? ZoneId.systemDefault() : original.timeZone();
        long now = System.currentTimeMillis();
        long previous = original == null ? 0 : original.next(now);
        long current = previous > 0 ? previous : original == null ? now + 300_000L : original.at();
        ZonedDateTime initial = Instant.ofEpochMilli(current).atZone(zone);
        LocalDate[] date = {initial.toLocalDate()};
        int rememberedTime=preferences.getInt("lastAlarmTime",-1);
        if(original==null&&rememberedTime>=0&&rememberedTime<1440){
            initial=Schedule.upcomingAt(ZonedDateTime.now(zone),
                    java.time.LocalTime.of(rememberedTime/60,rememberedTime%60));
            date[0]=initial.toLocalDate();
        }
        int[] days = {original == null ? preferences.getInt("lastAlarmDays",0) : original.days()};
        boolean[] dated = {days[0] == 0};
        String initialTarget = original == null ? (screen.equals("alarms")
                ? alarmFilter == 0 ? "both" : alarmFilter == 1 ? uid : personFilter.isEmpty() ? (partner().isEmpty() ? "other" : partner()) : personFilter
                : "both") : original.target();
        if (original != null && "other".equals(initialTarget) && !partner().isEmpty())
            initialTarget = resolved(original);
        String[] target = {initialTarget};
        android.app.Dialog editor = new android.app.Dialog(this, android.R.style.Theme_Material_Light_NoActionBar);
        LinearLayout page = column();
        page.setPadding(dp(20), dp(10), dp(20), dp(20));
        page.setBackgroundColor(design.background);
        page.addView(dialogHeader(original == null ? "Новый будильник" : "Будильник", editor::dismiss));
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(false);
        LinearLayout form = column();
        scroll.addView(form);
        page.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        LinearLayout wheels = row();
        wheels.setGravity(Gravity.CENTER);
        android.widget.NumberPicker hours = wheel(23, initial.getHour());
        android.widget.NumberPicker minutes = wheel(59, initial.getMinute());
        wheels.addView(hours, new LinearLayout.LayoutParams(0, dp(220), 1));
        TextView colon = text(":", 32, design.text, true);
        wheels.addView(colon);
        wheels.addView(minutes, new LinearLayout.LayoutParams(0, dp(220), 1));
        form.addView(wheels);
        EditText title = input("Надпись будильника", 80, 1);
        title.setText(original == null ? preferences.getString("lastAlarmTitle","Подъём") : original.title());
        LinearLayout.LayoutParams titleSpace = new LinearLayout.LayoutParams(-1, dp(58));
        titleSpace.topMargin = dp(12);
        form.addView(title, titleSpace);
        LinearLayout mode = row();
        TextView repeat = text("Повтор по дням", 14, design.text, true);
        TextView onDate = text("Выбрать дату", 14, design.text, true);
        for (TextView item : new TextView[]{repeat, onDate}) {
            item.setGravity(Gravity.CENTER);
            item.setMinHeight(dp(48));
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0, dp(48), 1);
            params.setMargins(dp(6), dp(18), dp(6), dp(12));
            mode.addView(item, params);
        }
        form.addView(mode);
        LinearLayout weekdays = row();
        weekdays.setGravity(Gravity.CENTER);
        for (int i = 0; i < 7; i++) {
            final int bit = 1 << i;
            TextView day = text(Schedule.DAYS[i], 12, design.text, true);
            day.setGravity(Gravity.CENTER);
            LinearLayout.LayoutParams size = new LinearLayout.LayoutParams(0, dp(42), 1);
            size.setMargins(dp(3), 0, dp(3), 0);
            weekdays.addView(day, size);
            day.setOnClickListener(view -> {
                days[0] ^= bit;
                day.setBackground(ripple((days[0] & bit) != 0 ? design.accent : design.soft, 20));
                day.setTextColor((days[0] & bit) != 0 ? design.surface : design.text);
            });
        }
        form.addView(weekdays);
        TextView dateValue = text("", 16, design.accent, true);
        dateValue.setGravity(Gravity.CENTER);
        dateValue.setMinHeight(dp(56));
        dateValue.setBackground(ripple(design.soft, 14));
        dateValue.setOnClickListener(view -> chooseAlarmDate(date[0], selected -> {
            date[0] = selected;
            dateValue.setText(selected.format(DateTimeFormatter.ofPattern("d MMMM yyyy", RU)) + "  ›");
        }));
        form.addView(dateValue);
        Runnable modeDisplay = () -> {
            repeat.setBackground(ripple(!dated[0] ? design.accent : design.soft, 14));
            onDate.setBackground(ripple(dated[0] ? design.accent : design.soft, 14));
            repeat.setTextColor(!dated[0] ? design.surface : design.text);
            onDate.setTextColor(dated[0] ? design.surface : design.text);
            weekdays.setVisibility(dated[0] ? View.GONE : View.VISIBLE);
            dateValue.setVisibility(dated[0] ? View.VISIBLE : View.GONE);
            dateValue.setText(date[0].format(DateTimeFormatter.ofPattern("d MMMM yyyy", RU)) + "  ›");
        };
        repeat.setOnClickListener(view -> { dated[0] = false; modeDisplay.run(); });
        onDate.setOnClickListener(view -> { dated[0] = true; modeDisplay.run(); });
        for (int i = 0; i < weekdays.getChildCount(); i++) {
            TextView item = (TextView) weekdays.getChildAt(i);
            boolean selected = (days[0] & (1 << i)) != 0;
            item.setBackground(ripple(selected ? design.accent : design.soft, 20));
            item.setTextColor(selected ? design.surface : design.text);
        }
        modeDisplay.run();
        TextView recipient = text("", 15, design.text, true);
        recipient.setPadding(dp(18), 0, dp(18), 0);
        recipient.setGravity(Gravity.CENTER_VERTICAL);
        recipient.setMinHeight(dp(58));
        recipient.setBackground(ripple(design.surface, 14));
        LinearLayout.LayoutParams recipientSpace = new LinearLayout.LayoutParams(-1, dp(58));
        recipientSpace.topMargin = dp(20);
        form.addView(recipient, recipientSpace);
        Runnable targetLabel = () -> recipient.setText("Звонить: " + ("both".equals(target[0]) ? "всем" : uid.equals(target[0]) ? "мне" : "other".equals(target[0]) ? "будущему участнику" : profileName(target[0])) + "  ▾");
        targetLabel.run();
        recipient.setOnClickListener(view -> {
            List<String> labels = new ArrayList<>();
            List<Runnable> actions = new ArrayList<>();
            labels.add("Всем"); actions.add(() -> { target[0] = "both"; targetLabel.run(); });
            labels.add("Мне"); actions.add(() -> { target[0] = uid; targetLabel.run(); });
            for(String id : members()) if(!id.equals(uid)){
                labels.add(profileName(id)); actions.add(()->{target[0]=id; targetLabel.run();});
            }
            if(partner().isEmpty()){labels.add("Будущему участнику"); actions.add(()->{target[0]="other";targetLabel.run();});}
            showPopup(recipient, labels, actions);
        });
        if (original != null && original.days() != 0 && original.next(now) > 0) {
            boolean skipped = original.skip() > now;
            TextView skip = smallButton(skipped ? "Вернуть ближайший звонок" : "Пропустить ближайший звонок",
                    false, () -> {
                        saveAlarm(original, revised(original,
                                skipped ? 0 : original.next(System.currentTimeMillis()), original.enabled()));
                        editor.dismiss();
                    });
            LinearLayout.LayoutParams skipSpace = new LinearLayout.LayoutParams(-1, dp(48));
            skipSpace.topMargin = dp(20);
            form.addView(skip, skipSpace);
        }
        TextView save = smallButton("Сохранить", true, () -> {
            String value = title.getText().toString().trim();
            if (value.isEmpty()) { title.setError("Введите надпись"); return; }
            LocalDate selectedDate = date[0];
            long at = selectedDate.atTime(hours.getValue(), minutes.getValue()).atZone(zone).toInstant().toEpochMilli();
            int repeatDays = dated[0] ? 0 : days[0];
            if (dated[0] && (original == null || original.enabled()) && at <= System.currentTimeMillis()) { tell("Выберите будущее время"); return; }
            if (!dated[0] && repeatDays == 0) { tell("Выберите дни повтора"); return; }
            boolean unchanged = original != null && repeatDays == original.days() && at == previous;
            String id = original == null || Schedule.LEGACY.equals(original.id())
                    ? roomRef().collection("schedules").document().getId() : original.id();
            Schedule alarm = new Schedule(id, value, unchanged ? original.at() : at, repeatDays, zone.getId(),
                    unchanged ? original.skip() : 0, original == null || original.enabled(), UUID.randomUUID().toString(), uid, false, target[0]);
            if(screen.equals("alarms")){
                alarmFilter="both".equals(target[0])?0:uid.equals(target[0])?1:2;
                if(alarmFilter==2)personFilter="other".equals(target[0])?"":target[0];
            }
            if(original==null)preferences.edit().putString("lastAlarmTitle",value)
                    .putInt("lastAlarmTime",hours.getValue()*60+minutes.getValue())
                    .putInt("lastAlarmDays",repeatDays).apply();
            saveAlarm(original, alarm);
            editor.dismiss();
        });
        save.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams saveSize = new LinearLayout.LayoutParams(-1, dp(56));
        saveSize.topMargin = dp(12);
        page.addView(save, saveSize);
        design.applyInsets(editor.getWindow(), page);
        editor.setContentView(page);
        editor.show();
        animateIn(page, 10, 180);
        editor.getWindow().setLayout(-1, -1);
        editor.getWindow().setStatusBarColor(design.background);
        editor.getWindow().setNavigationBarColor(design.background);
        editor.getWindow().setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
    }

    private void chooseAlarmDate(LocalDate initial, java.util.function.Consumer<LocalDate> accept) {
        LinearLayout wheels = row();
        wheels.setGravity(Gravity.CENTER);
        android.widget.NumberPicker day = wheel(31, initial.getDayOfMonth());
        day.setMinValue(1);
        android.widget.NumberPicker month = wheel(12, initial.getMonthValue());
        month.setMinValue(1);
        android.widget.NumberPicker year = wheel(2100, initial.getYear());
        year.setMinValue(LocalDate.now().getYear());
        wheels.addView(day, new LinearLayout.LayoutParams(0, dp(220), 1));
        wheels.addView(month, new LinearLayout.LayoutParams(0, dp(220), 1));
        wheels.addView(year, new LinearLayout.LayoutParams(0, dp(220), 1));
        customPrompt("Выбрать дату", wheels, "Готово", picker -> {
            int safeDay = Math.min(day.getValue(), java.time.YearMonth.of(year.getValue(), month.getValue()).lengthOfMonth());
            accept.accept(LocalDate.of(year.getValue(), month.getValue(), safeDay));
            picker.dismiss();
        });
    }

    private Schedule switchAlarm(Schedule alarm,boolean enabled){
        return alarm.withEnabled(enabled, uid, resolved(alarm), System.currentTimeMillis());
    }

    private Schedule revised(Schedule alarm,long skip,boolean enabled){
        return new Schedule(alarm.id(),alarm.title(),alarm.at(),alarm.days(),alarm.zone(),skip,enabled,
                UUID.randomUUID().toString(),uid,false,resolved(alarm));
    }

    private void toggleAlarm(Schedule original, Consumer<Schedule> showChange) {
        Schedule changed = switchAlarm(original, !original.enabled());
        boolean legacy = Schedule.LEGACY.equals(original.id());
        DocumentReference reference = roomRef();
        String activeRoom = roomId;
        if (legacy) {
            UUID migration = UUID.nameUUIDFromBytes(original.version().getBytes(java.nio.charset.StandardCharsets.UTF_8));
            changed = changed.revision("legacy-" + migration, uid, changed.skip(), changed.enabled());
            legacyMigrationId = changed.id();
            AlarmCard card = alarmCards.remove(original.id());
            if (card != null) alarmCards.put(changed.id(), card);
        }
        Schedule pending = changed;
        pendingAlarms.put(pending.id(), pending);
        showChange.accept(pending);
        if (!pending.enabled()) AlarmSound.stopAlarm(this, original.id());
        requestAlarmRender();

        Task<Void> write;
        DocumentReference target = reference.collection("schedules").document(pending.id());
        if (legacy) {
            write = database.batch()
                    .update(reference, "alarmAt", 0L, "alarmVersion", UUID.randomUUID().toString())
                    .set(target, pending.cloudFields()).commit();
        } else {
            Map<String, Object> fields = new HashMap<>();
            fields.put("enabled", pending.enabled());
            fields.put("skip", pending.skip());
            fields.put("version", pending.version());
            fields.put("author", uid);
            fields.put("updated", FieldValue.serverTimestamp());
            if (pending.at() != original.at()) fields.put("at", pending.at());
            if (!pending.target().equals(original.target())) fields.put("target", pending.target());
            write = target.update(fields);
        }
        Schedule local = RoomSync.ringsFor(room, pending, uid) ? pending : null;
        LocalAlarms.changeShared(this, activeRoom, original.id(), local);
        write.addOnFailureListener(error -> {
            if (!activeRoom.equals(roomId) || isDestroyed()) return;
            if (legacy && pending.id().equals(legacyMigrationId)) legacyMigrationId = null;
            pendingAlarms.remove(pending.id(), pending);
            refreshSharedAlarms();
            requestAlarmRender();
            tell("Не удалось переключить будильник.");
        });
    }

    private void saveAlarm(Schedule original, Schedule alarm) {
        DocumentReference roomReference = roomRef();
        boolean legacy = original != null && Schedule.LEGACY.equals(original.id());
        String id = Schedule.LEGACY.equals(alarm.id()) ? roomReference.collection("schedules").document().getId() : alarm.id();
        DocumentReference target = roomReference.collection("schedules").document(id);
        if (original == null) {
            target.set(alarm.cloudFields()).addOnFailureListener(error -> tell("Не удалось сохранить будильник."));
            return;
        }
        database.runTransaction(transaction -> {
            DocumentSnapshot current = transaction.get(legacy ? roomReference : target);
            if (!current.exists() || !original.version().equals(Schedule.text(current, legacy ? "alarmVersion" : "version"))) {
                return false;
            }
            if (legacy) transaction.update(roomReference, "alarmAt", 0L, "alarmVersion", UUID.randomUUID().toString());
            transaction.set(target, alarm.cloudFields());
            return true;
        }).addOnSuccessListener(saved -> {
            if (!saved) tell("Будильник уже изменён на другом устройстве.");
        }).addOnFailureListener(error -> tell("Не удалось сохранить будильник. Проверьте интернет."));
    }

    private void addHeading(String title, String label, Runnable action) {
        LinearLayout bar = row();
        bar.setPadding(0, 0, 0, dp(14));
        TextView heading = text(title, 34, design.text, false);
        heading.setTypeface(design.title);
        heading.setLetterSpacing(-.045f);
        heading.setMaxLines(1);
        heading.setAutoSizeTextTypeUniformWithConfiguration(20, 34, 1, android.util.TypedValue.COMPLEX_UNIT_SP);
        bar.addView(heading, new LinearLayout.LayoutParams(0, -2, 1));
        ImageView add = iconButton(R.drawable.ic_add, label, action);
        add.setBackground(ripple(design.accent, 24));
        add.setImageTintList(ColorStateList.valueOf(design.surface));
        bar.addView(add, new LinearLayout.LayoutParams(dp(46), dp(46)));
        content.addView(bar);
    }

    private void renderNotes() {
        if (selectedNotes.isEmpty()) addHeading("Заметки", "Добавить заметку", () -> {
            if (archive) openFolder("", false);
            editNote(null, false, null);
        });
        else selectionHeader(selectedNotes.size(), () -> {
            for (DocumentSnapshot note : notes) if (flag(note, "archived") == archive && inFolder(note) && matchesSearch(note)) selectedNotes.add(note.getId());
            render(false);
        }, () -> { selectedNotes.clear(); render(false); });
        if(selectedNotes.isEmpty()){
            folderBar();
            EditText search=input("Найти заметку",100,1);noteSearch=search;search.setText(noteQuery);
            content.addView(search);
            LinearLayout results=column();content.addView(results);
            renderNoteResults(results);
            search.addTextChangedListener(new android.text.TextWatcher(){
                @Override public void beforeTextChanged(CharSequence s,int start,int count,int after){}
                @Override public void onTextChanged(CharSequence value,int start,int before,int count){
                    noteQuery=value.toString();renderNoteResults(results);
                }
                @Override public void afterTextChanged(android.text.Editable value){}
            });
        }else renderNoteResults(content);
    }

    private boolean matchesSearch(DocumentSnapshot note){
        String query=noteQuery.trim().toLowerCase(RU);
        if(query.isEmpty())return true;
        return (Schedule.text(note,"text")+" "+Schedule.text(note,"tag")).toLowerCase(RU).contains(query)
                || NoteItems.read(note).stream().anyMatch(item->item.text().toLowerCase(RU).contains(query));
    }

    private void renderNoteResults(LinearLayout results){
        if(results!=content)results.removeAllViews();
        List<DocumentSnapshot> filtered=new ArrayList<>();
        for(DocumentSnapshot note:notes)if(flag(note,"archived")==archive&&inFolder(note)&&matchesSearch(note))filtered.add(note);
        if(!archive)filtered.sort(Comparator.comparing(note->!flag(note,"pinned")));
        if(filtered.isEmpty())addText(results,noteQuery.trim().isEmpty()?"Здесь пока нет заметок":"Ничего не найдено",15,design.muted,false);
        for(DocumentSnapshot note:filtered)noteCard(results,note,!archive);
    }

    private void noteCard(LinearLayout parent, DocumentSnapshot note, boolean showItems) {
        LinearLayout panel = card(parent);
        boolean selecting = !selectedNotes.isEmpty() && screen.equals("notes");
        boolean selected = selectedNotes.contains(note.getId()) && screen.equals("notes");
        if (selected) panel.setBackground(shape(design.soft, design.radius, design.accent));
        panel.setOnLongClickListener(view -> { toggleNoteSelection(note.getId()); return true; });
        panel.setOnClickListener(view -> {
            if (selecting) toggleNoteSelection(note.getId());
            else editNote(note, false, null);
        });
        LinearLayout title = row();
        if (selecting) {
            TextView marker = text(selected ? "✓" : "", 18, design.accent, true);
            marker.setGravity(Gravity.CENTER);
            marker.setBackground(shape(selected ? design.surface : design.background, 16, design.accent));
            LinearLayout.LayoutParams markerSize = new LinearLayout.LayoutParams(dp(34), dp(34));
            markerSize.rightMargin = dp(12);
            title.addView(marker, markerSize);
        } else {
            CheckBox done = checkbox("", flag(note, "done"));
            done.setContentDescription("Отметить заметку «" + Schedule.text(note, "text") + "»");
            done.setOnCheckedChangeListener((view, checked) -> updateNote(note, "done", checked));
            title.addView(done);
        }
        TextView label = text(Schedule.text(note, "text"), 16, design.text, true);
        if (flag(note, "done")) label.setPaintFlags(label.getPaintFlags() | Paint.STRIKE_THRU_TEXT_FLAG);
        label.setOnClickListener(view -> {
            if (selecting) toggleNoteSelection(note.getId());
            else editNote(note, false, null);
        });
        label.setOnLongClickListener(view -> { toggleNoteSelection(note.getId()); return true; });
        title.addView(label, new LinearLayout.LayoutParams(0, -2, 1));
        panel.addView(title);
        String imageData=Schedule.text(note,"image");
        if(!imageData.isEmpty()){
            ImageView picture=new ImageView(this);
            picture.setScaleType(ImageView.ScaleType.FIT_CENTER);
            picture.setContentDescription("Открыть фото заметки");
            picture.setBackground(shape(design.background,16,0));picture.setClipToOutline(true);
            if(!selecting)picture.setOnClickListener(view->openNotePhoto(imageData));
            LinearLayout.LayoutParams size=new LinearLayout.LayoutParams(-1,dp(170));
            size.topMargin=dp(8);size.bottomMargin=dp(10);panel.addView(picture,size);
            NotePhoto.loadThumbnail(imageData, picture);
        }


        List<String> details = new ArrayList<>();
        String tag = Schedule.text(note, "tag");
        if (!tag.isEmpty()) details.add(tag);
        if (flag(note, "pinned")) details.add("Закреплено");
        long due = Schedule.number(note, "dueAt");
        if (due > 0) details.add(format(due, "d MMM · HH:mm"));
        String author=Schedule.text(note,"author");
        var image=photoBitmap(profilePhoto(author));
        if(image!=null){
            LinearLayout byline=row();
            ImageView photo=avatarView(image,profileName(author),null);
            LinearLayout.LayoutParams photoSize=new LinearLayout.LayoutParams(dp(24),dp(24));photoSize.rightMargin=dp(8);
            byline.addView(photo,photoSize);addText(byline,profileName(author),12,design.muted,false);panel.addView(byline);
        }else details.add(author.isEmpty()?"Автор не указан":profileName(author));
        if (!details.isEmpty()) addText(panel, String.join(" · ", details), 12, design.muted, false);

        List<NoteItems.Item> items = NoteItems.read(note);
        if (showItems && !selecting) {
            for (NoteItems.Item item : items) {
                CheckBox check = checkbox(item.text(), item.done());
                if (item.done()) check.setPaintFlags(check.getPaintFlags() | Paint.STRIKE_THRU_TEXT_FLAG);
                check.setOnCheckedChangeListener((view, checked) -> note.getReference()
                        .update(FieldPath.of("items", item.id(), "done"), checked,
                                FieldPath.of("updated"), FieldValue.serverTimestamp())
                        .addOnFailureListener(error -> tell("Не удалось обновить пункт списка.")));
                panel.addView(check);
            }
        } else if (!items.isEmpty()) {
            long completed = items.stream().filter(NoteItems.Item::done).count();
            addText(panel, "Список · " + completed + " из " + items.size(), 12, design.muted, false);
        }
        if(!selecting && screen.equals("notes")){
            {
                ImageView move=iconButton(R.drawable.ic_folder_move,"Переместить в папку",()->{});
                move.setOnClickListener(v->folderPicker(move,id->updateNote(note,"folder",id)));
                move.setOnLongClickListener(v->v.startDragAndDrop(android.content.ClipData.newPlainText("note",note.getId()),
                        new View.DragShadowBuilder(v),note,0));
                title.addView(move,new LinearLayout.LayoutParams(dp(44),dp(44)));
            }
            swipe(parent,panel,false,()->updateNote(note,"archived",!flag(note,"archived")));
        }
    }

    private void toggleNoteSelection(String id) {
        if (!selectedNotes.add(id)) selectedNotes.remove(id);
        render(false);
    }

    private void updateNote(DocumentSnapshot note, String field, Object value) {
        note.getReference().update(field, value, "updated", FieldValue.serverTimestamp())
                .addOnFailureListener(error -> tell("Не удалось обновить заметку."));
    }

    private void editNote(DocumentSnapshot original, boolean copy, String[] template) {
        DocumentSnapshot existing = copy ? null : original;
        List<NoteItems.Item> oldItems = NoteItems.read(original);
        LinearLayout box = column();
        EditText text = input("Текст заметки", 4000, 2);
        EditText tag = input("Метка", 40, 1);
        EditText checklist = input("По одному пункту на строку", 6500, 3);
        if (original != null) {
            text.setText(Schedule.text(original, "text"));
            tag.setText(Schedule.text(original, "tag"));
            checklist.setText(oldItems.stream().map(NoteItems.Item::text).collect(java.util.stream.Collectors.joining("\n")));
        } else if (template != null) {
            text.setText(template[0]);
            checklist.setText(template[1]);
        }
        String folderId=existing==null?folderFilter:Schedule.text(existing,"folder");
        String[] folder={folders.containsKey(folderId)?folderId:""};
        TextView move = smallButton(folderName(folder[0])+" ▾",false,()->{});
        move.setOnClickListener(v->folderPicker(move,id->{folder[0]=id;move.setText(folderName(id)+" ▾");}));
        box.addView(move);
        box.addView(text);
        String initialImage=original==null?"":Schedule.text(original,"image");
        String[] attachment={initialImage};
        boolean[] loading={false};
        ImageView draftPhoto=new ImageView(this);draftPhoto.setScaleType(ImageView.ScaleType.FIT_CENTER);
        TextView removePhoto=smallButton("Убрать фото",false,()->{});
        TextView pickPhoto=smallButton("＋ Добавить фото",false,()->{});
        Runnable refreshPhoto=()->{
            boolean hasPhoto=!attachment[0].isEmpty();
            draftPhoto.setVisibility(hasPhoto?View.VISIBLE:View.GONE);
            draftPhoto.setImageBitmap(hasPhoto?NotePhoto.thumbnail(attachment[0]):null);
            pickPhoto.setText(loading[0]?"Загрузка…":hasPhoto?"Заменить фото":"＋ Добавить фото");
            pickPhoto.setEnabled(!loading[0]);
            removePhoto.setVisibility(hasPhoto&&!loading[0]?View.VISIBLE:View.GONE);
        };
        pickPhoto.setOnClickListener(view->{
            notePhotoReceiver=value->{loading[0]=false;if(value!=null)attachment[0]=value;refreshPhoto.run();};
            loading[0]=true;refreshPhoto.run();
            try{startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT).setType("image/*").addCategory(Intent.CATEGORY_OPENABLE),6);}
            catch(android.content.ActivityNotFoundException error){
                notePhotoReceiver=null;loading[0]=false;refreshPhoto.run();tell("Не удалось открыть выбор изображения");
            }
        });
        removePhoto.setOnClickListener(view->{attachment[0]="";refreshPhoto.run();});
        box.addView(draftPhoto,new LinearLayout.LayoutParams(-1,dp(144)));
        box.addView(pickPhoto);box.addView(removePhoto);refreshPhoto.run();

        box.addView(tag);
        addText(box, "Чек-лист", 15, design.text, true).setPadding(0, dp(18), 0, 0);
        box.addView(checklist);
        addText(box, "Срок и напоминание", 15, design.text, true).setPadding(0, dp(18), 0, 0);
        long originalDue = existing == null ? 0 : Schedule.number(existing, "dueAt");
        long[] due = {originalDue};
        Button dueButton = editorButton(due[0] == 0 ? "Указать срок" : format(due[0], "d MMM · HH:mm"));
        Button clear = editorButton("Убрать срок");
        dueButton.setOnClickListener(view -> pickDateTime(Math.max(due[0], System.currentTimeMillis() + 300_000L),
                ZoneId.systemDefault(), value -> { due[0] = value; clear.setVisibility(View.VISIBLE); dueButton.setText(format(value, "d MMM · HH:mm")); }));
        box.addView(dueButton);
        String[] scopes = {"none", "self", "other", "both"};
        String[] reminders = {"Без напоминания", "Только мне", "Первому партнёру", "Всей группе"};
        String currentReminder = existing == null ? "none" : Schedule.text(existing, "reminder");
        if (existing != null && !uid.equals(Schedule.text(existing, "reminderOwner"))) {
            if ("self".equals(currentReminder)) currentReminder = "other";
            else if ("other".equals(currentReminder)) currentReminder = "self";
        }
        int initial = 0;
        for (int i = 0; i < scopes.length; i++) if (scopes[i].equals(currentReminder)) initial = i;
        int originalChoice = initial;
        int[] scope = {initial};
        Button reminder = editorButton(reminders[initial]);
        reminder.setOnClickListener(view -> {
            choiceAnchor = reminder;
            choose("Кому напомнить", reminders, scope[0], choice -> {
                scope[0] = choice;
                reminder.setText(reminders[choice]);
            });
            choiceAnchor = null;
        });
        box.addView(reminder);
        clear.setOnClickListener(view -> {
            clear.setVisibility(View.GONE);
            due[0] = 0;
            scope[0] = 0;
            dueButton.setText("Указать срок");
            reminder.setText(reminders[0]);
        });
        clear.setVisibility(due[0] == 0 ? View.GONE : View.VISIBLE);
        box.addView(clear);
        android.app.Dialog editor = new android.app.Dialog(this, android.R.style.Theme_Material_Light_NoActionBar);
        LinearLayout page = column();
        page.setBackgroundColor(design.background);
        page.setPadding(dp(18), dp(10), dp(18), dp(18));
        page.addView(dialogHeader(existing == null ? "Новая заметка" : "Заметка", editor::dismiss));
        ScrollView form = new ScrollView(this);
        form.addView(box);
        page.addView(form, new LinearLayout.LayoutParams(-1, 0, 1));
        TextView save = smallButton("Сохранить", true, () -> {
            if(loading[0]){tell("Дождитесь загрузки фото");return;}
            String value = text.getText().toString().trim();
            if (value.isEmpty()) { text.setError("Введите текст."); return; }
            if (scope[0] != 0 && due[0] == 0) { tell("Сначала укажите срок."); return; }
            boolean alarmChanged = due[0] != originalDue || scope[0] != originalChoice;
            if (alarmChanged && scope[0] != 0 && due[0] <= System.currentTimeMillis()) {
                tell("Для напоминания выберите время в будущем.");
                return;
            }
            if (alarmChanged && scope[0] > 1 && partner().isEmpty()) {
                tell("Сначала пригласите второго участника.");
                return;
            }
            List<NoteItems.Item> items;
            try {
                items = NoteItems.parse(checklist.getText().toString(), oldItems, copy);
            } catch (IllegalArgumentException error) {
                checklist.setError(error.getMessage());
                return;
            }
            Map<String, Object> fields = new HashMap<>();
            if (existing == null || !value.equals(Schedule.text(existing, "text"))) fields.put("text", value);
            String tagText = tag.getText().toString().trim();
            if (existing == null || !tagText.equals(Schedule.text(existing, "tag"))) fields.put("tag", tagText);
            if (alarmChanged) {
                fields.put("dueAt", due[0]);
                fields.put("reminder", scopes[scope[0]]);
                fields.put("reminderOwner", scope[0] == 0 ? "" : uid);
            }
            if(existing==null || !folder[0].equals(Schedule.text(existing,"folder"))) fields.put("folder",folder[0]);
            if(existing==null ? !attachment[0].isEmpty() : !initialImage.equals(attachment[0]))fields.put("image",attachment[0]);
            saveNote(existing, fields, oldItems, items);
            editor.dismiss();
            if (alarmChanged && scope[0] != 0) requestNotifications();
        });
        LinearLayout.LayoutParams saveSize = new LinearLayout.LayoutParams(-1, dp(54));
        saveSize.topMargin = dp(12);
        page.addView(save, saveSize);
        design.applyInsets(editor.getWindow(), page);
        editor.setContentView(page);
        editor.show();
        animateIn(page, 10, 180);
        editor.getWindow().setLayout(-1, -1);
        editor.getWindow().setStatusBarColor(design.background);
        editor.getWindow().setNavigationBarColor(design.background);
        editor.getWindow().setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        if(widgetPickPhoto){widgetPickPhoto=false;pickPhoto.post(pickPhoto::performClick);}
    }

    private void saveNote(DocumentSnapshot existing, Map<String, Object> fields,
                          List<NoteItems.Item> oldItems, List<NoteItems.Item> items) {
        com.google.android.gms.tasks.Task<Void> write;
        if (existing == null) {
            fields.put("author",uid); fields.put("done", false);
            fields.put("updated", FieldValue.serverTimestamp());
            Map<String, Object> checklist = new HashMap<>();
            for (NoteItems.Item item : items) checklist.put(item.id(), item.fields());
            fields.put("items", checklist);
            write = roomRef().collection("notes").document().set(fields);
        } else {
            List<Object> changed = new ArrayList<>();
            fields.forEach((key, value) -> {
                changed.add(FieldPath.of(key));
                changed.add(value);
            });
            Map<String, NoteItems.Item> remaining = new HashMap<>();
            for (NoteItems.Item old : oldItems) remaining.put(old.id(), old);
            for (NoteItems.Item item : items) {
                NoteItems.Item old = remaining.remove(item.id());
                if (old == null) {
                    changed.add(FieldPath.of("items", item.id()));
                    changed.add(item.fields());
                } else if (old.position() != item.position()) {
                    changed.add(FieldPath.of("items", item.id(), "position"));
                    changed.add(item.position());
                }
            }
            for (String removed : remaining.keySet()) {
                changed.add(FieldPath.of("items", removed));
                changed.add(FieldValue.delete());
            }
            if (changed.isEmpty()) return;
            write = existing.getReference().update(FieldPath.of("updated"), FieldValue.serverTimestamp(), changed.toArray());
        }
        write.addOnFailureListener(error -> tell("Не удалось сохранить заметку."));
    }

    private void renderSettings() {
        heading("Настройки");
        var current = FirebaseAuth.getInstance().getCurrentUser();
        if (current != null) {
            LinearLayout account = card(content);
            addText(account, "Аккаунт", 19, design.text, true);
            if (current.isAnonymous()) {
                addText(account, "Привяжите Google на этом телефоне, чтобы открыть текущую группу на сайте.", 14, design.muted, false);
                button(account, "Привязать Google", true, this::googleSignIn);
            } else if (current.getEmail() != null) {
                addText(account, current.getEmail(), 14, design.text, false);
            }
        }
        LinearLayout appearance = card(content);
        addText(appearance, "Оформление", 19, design.text, true);
        int[] styles={5,1,2,3,4,6};
        String[] styleNames=new String[styles.length];int activeStyle=0;
        for(int index=0;index<styles.length;index++){
            styleNames[index]=Design.NAMES[styles[index]];
            if(styles[index]==design.style)activeStyle=index;
        }
        int styleIndex=activeStyle;
        setting(appearance,"Стиль",styleNames[styleIndex],()->choose("Стиль",styleNames,styleIndex,
                selected->changeAppearance("style",styles[selected])));
        setting(appearance, "Тема", Design.MODES[design.mode], () ->
                choose("Тема", Design.MODES, design.mode, selected -> changeAppearance("themeMode", selected)));
        if (design.style != 5) setting(appearance, "Акцент", Design.ACCENTS[design.selectedAccent], () ->
                choose("Акцент", Design.ACCENTS, design.selectedAccent, selected -> changeAppearance("accent", selected)));
        LinearLayout audio = card(content);
        addText(audio, "Будильники на этом телефоне", 19, design.text, true);
        toggle(audio, "Включить общие будильники", preferences.getBoolean("allowAlarms", false), this::alarmPermission);
        if (preferences.getBoolean("allowAlarms", false) && !AlarmReceiver.canSchedule(this)) {
            button(audio, "Разрешить точные будильники", false, () -> alarmPermission(true));
        }
        if (Build.VERSION.SDK_INT >= 28) {
            toggle(audio, "Завершать мобильный звонок перед сигналом",
                    preferences.getBoolean("endMobileCall", false), enabled -> {
                preferences.edit().putBoolean("endMobileCall", enabled).apply();
                if (enabled && checkSelfPermission(Manifest.permission.ANSWER_PHONE_CALLS)
                        != PackageManager.PERMISSION_GRANTED) {
                    requestPermissions(new String[]{Manifest.permission.ANSWER_PHONE_CALLS}, 3);
                }
            });
            addText(audio, "Попытка завершить обычный звонок при запуске будильника. Зависит от телефона. Звонки мессенджеров не поддерживаются.",
                    12, design.muted, false);
        }
        setting(audio, "Мелодия", ringtoneTitle(), this::pickRingtone);
        toggle(audio, "Вибрация", preferences.getBoolean("vibrate", true), enabled ->
                preferences.edit().putBoolean("vibrate", enabled).apply());
        int minutes = preferences.getInt("snoozeMinutes", 5);
        setting(audio, "Отложить звонок", minutes + " мин", () ->
                choose("На сколько откладывать", new String[]{"5 минут", "10 минут", "15 минут"}, minutes / 5 - 1,
                        index -> {
                            preferences.edit().putInt("snoozeMinutes", (index + 1) * 5).apply();
                            render(false);
                        }));
        LinearLayout alerts = card(content);
        addText(alerts, "Уведомления", 19, design.text, true);
        toggle(alerts, "Напоминания из заметок", preferences.getBoolean("allowReminders", true), enabled -> {
            preferences.edit().putBoolean("allowReminders", enabled).apply();
            LocalAlarms.settingsChanged(this);
            if (enabled) requestNotifications();
        });
        toggle(alerts, "Изменения общих будильников", preferences.getBoolean("changeAlerts", true), enabled -> {
            preferences.edit().putBoolean("changeAlerts", enabled).apply();
            if (enabled) requestNotifications();
        });
        addText(alerts, "Когда приложение закрыто, Android обновляет данные периодически. Изменение может прийти с задержкой.",
                12, design.muted, false);
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) {
            button(alerts, "Разрешить уведомления", false, this::requestNotifications);
        }
        if(android.os.Build.VERSION.SDK_INT>=34 && !getSystemService(android.app.NotificationManager.class).canUseFullScreenIntent()){
            button(alerts,"Разрешить экран звонка",false,()->startActivity(new Intent(
                Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT,Uri.parse("package:"+getPackageName()))));
        }
        if(room!=null){
            button(content,"Участники группы",false,this::showMembers);
            if(members().size()<10)button(content,"Поделиться приглашением",false,this::shareCode);
            button(content,"Выйти из группы",false,this::leaveGroup);
        }
    }

    private void offerAlarmPermissions(){
        if(!preferences.getBoolean("alarmSetupShown",false)){
            preferences.edit().putBoolean("alarmSetupShown",true).apply();
            if(!preferences.getBoolean("allowAlarms",false)||!AlarmReceiver.canSchedule(this))
                handler.post(()->customPrompt("Разрешить будильники",text("Android попросит доступ к точным будильникам.",15,design.text,false),
                    "Разрешить",window->{window.dismiss();alarmPermission(true);}));
        }
    }

    private void alarmPermission(boolean enabled) {
        preferences.edit().putBoolean("allowAlarms", enabled).apply();
        BackgroundSync.start(this);
        LocalAlarms.settingsChanged(this);
        if (!enabled) stopService(new Intent(this, AlarmSound.class));
        if (enabled) {
            if (Build.VERSION.SDK_INT >= 31 && !AlarmReceiver.canSchedule(this)) {
                preferences.edit().putBoolean("awaitAlarmPermission",true).apply();
                startActivity(new Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:" + getPackageName())));
            } else requestNotifications();
        }
        render(false);
    }

    private void requestNotifications() {
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 1);
        }
    }

    private void pickRingtone(){
        RingtoneManager manager=new RingtoneManager(this);manager.setType(RingtoneManager.TYPE_ALARM);
        List<String> titles=new ArrayList<>();List<Runnable> actions=new ArrayList<>();
        titles.add("По умолчанию");actions.add(()->selectRingtone(""));
        try(var tones=manager.getCursor()){
            while(tones.moveToNext()){
                Uri uri=manager.getRingtoneUri(tones.getPosition());
                if(uri==null)continue;
                titles.add(tones.getString(RingtoneManager.TITLE_COLUMN_INDEX));
                actions.add(()->selectRingtone(uri.toString()));
            }
        }
        if(choiceAnchor!=null)showPopup(choiceAnchor,titles,actions);else showPopup("Мелодия",titles,actions);
    }

    private void selectRingtone(String uri){
        preferences.edit().putString("ringtone",uri).apply();render(false);
    }

    private Uri ringtone() {
        String stored = preferences.getString("ringtone", "");
        return stored.isEmpty() ? RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM) : Uri.parse(stored);
    }

    private String ringtoneTitle() {
        if (preferences.getString("ringtone", "").isEmpty()) return "Системная";
        android.media.Ringtone sound = RingtoneManager.getRingtone(this, ringtone());
        return sound == null ? "Системная" : sound.getTitle(this);
    }

    private java.util.function.Consumer<String> notePhotoReceiver;
    private byte[] pendingGalleryPhoto;

    private void openNotePhoto(String data){
        android.graphics.Bitmap bitmap=NotePhoto.decode(data,1600);
        if(bitmap==null){tell("Не удалось открыть фото");return;}
        android.app.Dialog dialog=new android.app.Dialog(this,android.R.style.Theme_Material_NoActionBar);
        LinearLayout page=column();page.setBackgroundColor(0xff101010);
        LinearLayout toolbar=row();toolbar.setPadding(dp(10),dp(8),dp(10),dp(8));
        toolbar.addView(new View(this),new LinearLayout.LayoutParams(0,1,1));
        toolbar.addView(smallButton("Сохранить в галерею",false,()->saveGalleryPhoto(android.util.Base64.decode(data,android.util.Base64.DEFAULT))));
        toolbar.addView(iconButton(R.drawable.ic_close,"Закрыть фото",dialog::dismiss),new LinearLayout.LayoutParams(dp(44),dp(44)));
        page.addView(toolbar);
        NotePhoto.Viewer image=new NotePhoto.Viewer(this);image.setImageBitmap(bitmap);
        image.setContentDescription("Фото. Сведите или разведите пальцы для масштаба");
        page.addView(image,new LinearLayout.LayoutParams(-1,0,1));
        design.applyInsets(dialog.getWindow(), page);
        dialog.setContentView(page);dialog.show();dialog.getWindow().setLayout(-1,-1);
    }

    private void saveGalleryPhoto(byte[] bytes){
        if(Build.VERSION.SDK_INT<29 && checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE)!=PackageManager.PERMISSION_GRANTED){
            pendingGalleryPhoto=bytes;requestPermissions(new String[]{Manifest.permission.WRITE_EXTERNAL_STORAGE},8);return;
        }
        new Thread(()->{
            try{NotePhoto.saveToGallery(this,bytes);runOnUiThread(()->tell("Фото сохранено в галерею"));}
            catch(Exception error){runOnUiThread(()->tell("Не удалось сохранить фото"));}
        },"note-photo-save").start();
    }

    @Override public void onRequestPermissionsResult(int request,String[] permissions,int[] values){
        super.onRequestPermissionsResult(request,permissions,values);
        if(request==8){
            byte[] bytes=pendingGalleryPhoto;pendingGalleryPhoto=null;
            if(bytes!=null&&values.length>0&&values[0]==PackageManager.PERMISSION_GRANTED)saveGalleryPhoto(bytes);
            else tell("Разрешите запись в галерею");
        }
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if(request==6){
            var callback=notePhotoReceiver;notePhotoReceiver=null;
            if(callback==null)return;
            if(result!=RESULT_OK||data==null||data.getData()==null){callback.accept(null);return;}
            Uri uri=data.getData();
            new Thread(()->{
                try{
                    String image=NotePhoto.encode(this,uri);
                    runOnUiThread(()->callback.accept(image));
                }catch(Exception error){runOnUiThread(()->{callback.accept(null);tell("Не удалось открыть фото");});}
            },"note-photo-import").start();
            return;
        }
        if(request==5){
            var callback=photoReceiver;photoReceiver=null;
            if(result==RESULT_OK&&data!=null&&data.getData()!=null&&callback!=null){
                try{callback.accept(encodePhoto(data.getData()));}
                catch(java.io.IOException|RuntimeException error){tell("Не удалось открыть фотографию");}
            }
            return;
        }

        if (request == 2 && result == RESULT_OK && data != null) {
            Uri selected = data.getParcelableExtra(RingtoneManager.EXTRA_RINGTONE_PICKED_URI);
            preferences.edit().putString("ringtone", selected == null || RingtoneManager.isDefault(selected) ? "" : selected.toString()).apply();
            render(false);
        }
    }

    private void changeAppearance(String key, int value) {
        preferences.edit().putInt(key, value).apply();
        TodayWidget.updateAll(this);
        render(false);
    }

    private void choose(String title, String[] choices, int checked, IntConsumer action) {
        List<String> labels = new ArrayList<>();
        List<Runnable> actions = new ArrayList<>();
        for (int i = 0; i < choices.length; i++) {
            final int index = i;
            labels.add((i == checked ? "✓  " : "     ") + choices[i]);
            actions.add(() -> action.accept(index));
        }
        if (choiceAnchor != null) showPopup(choiceAnchor, labels, actions);
        else showPopup(title, labels, actions);
    }

    private void showPopup(View anchor, List<String> labels, List<Runnable> actions) {
        LinearLayout panel = column();
        panel.setPadding(dp(6), dp(6), dp(6), dp(6));
        panel.setBackground(shape(design.surface, 16, design.soft));
        int width = Math.min(Math.max(anchor.getWidth(), dp(220)), dp(280));
        ScrollView options=new ScrollView(this); options.addView(panel);
        PopupWindow popup = new PopupWindow(options, width, -2, true);
        popup.setHeight(Math.min(dp(12+50*labels.size()),popup.getMaxAvailableHeight(anchor)-dp(4)));
        popup.setBackgroundDrawable(shape(design.surface, 16, design.soft));
        popup.setOutsideTouchable(true);
        popup.setElevation(dp(12));
        for (int i = 0; i < labels.size(); i++) {
            Runnable action = actions.get(i);
            TextView option = text(labels.get(i), 15, design.text, false);
            option.setPadding(dp(16), 0, dp(12), 0);
            option.setGravity(Gravity.CENTER_VERTICAL);
            option.setMinHeight(dp(50));
            option.setBackground(ripple(design.surface, 10));
            option.setOnClickListener(view -> { popup.dismiss(); action.run(); });
            panel.addView(option);
        }
        popup.showAsDropDown(anchor, Math.max(0, anchor.getWidth() - width), dp(4));
        animateIn(panel, 4, 130);
    }

    private void showPopup(String title, List<String> labels, List<Runnable> actions) {
        LinearLayout panel = column();
        android.app.Dialog sheet = customPrompt(title, panel, null, null);
        for (int i = 0; i < labels.size(); i++) {
            Runnable action = actions.get(i);
            TextView option = text(labels.get(i), 16, design.text, false);
            option.setPadding(dp(14), 0, dp(14), 0);
            option.setGravity(Gravity.CENTER_VERTICAL);
            option.setMinHeight(dp(56));
            option.setBackground(ripple(design.surface, 12));
            option.setOnClickListener(view -> { sheet.dismiss(); action.run(); });
            panel.addView(option);
        }
    }

    private void confirm(String message, Runnable action) {
        LinearLayout options = column();
        android.app.Dialog prompt = customPrompt(message, options, "Удалить", sheet -> {
            sheet.dismiss();
            action.run();
        });
        button(options, "Отмена", false, prompt::dismiss);
    }

    private void pickDateTime(long time, ZoneId zone, LongConsumer save) {
        ZonedDateTime selected = Instant.ofEpochMilli(time).atZone(zone);
        LocalDate[] date = {selected.toLocalDate()};
        android.app.Dialog picker = new android.app.Dialog(this,
                android.R.style.Theme_Material_Light_NoActionBar);
        LinearLayout page = column();
        page.setPadding(dp(22), dp(24), dp(22), dp(24));
        page.setBackgroundColor(design.background);
        page.addView(dialogHeader("Время напоминания", picker::dismiss));
        LinearLayout wheels = row();
        wheels.setGravity(Gravity.CENTER);
        android.widget.NumberPicker hours = wheel(23, selected.getHour());
        android.widget.NumberPicker minutes = wheel(59, selected.getMinute());
        wheels.addView(hours, new LinearLayout.LayoutParams(dp(110), dp(260)));
        TextView colon = text(":", 36, design.text, false);
        wheels.addView(colon);
        wheels.addView(minutes, new LinearLayout.LayoutParams(dp(110), dp(260)));
        page.addView(wheels, new LinearLayout.LayoutParams(-1, dp(300)));
        TextView countdown = text("", 15, design.muted, false);
        countdown.setGravity(Gravity.CENTER);
        page.addView(countdown);
        Runnable update = () -> {
            long value = date[0].atTime(hours.getValue(), minutes.getValue()).atZone(zone).toInstant().toEpochMilli();
            long remaining = (value - System.currentTimeMillis()) / 60000;
            countdown.setText(remaining > 0 ? "Через " + remaining / 60 + " ч " + remaining % 60 + " мин" : "Выберите будущее время");
        };
        hours.setOnValueChangedListener((view, old, value) -> update.run());
        minutes.setOnValueChangedListener((view, old, value) -> update.run());
        TextView day = smallButton(date[0].format(DateTimeFormatter.ofPattern("d MMMM", RU)), false, () ->
                chooseAlarmDate(date[0], picked -> {
                    date[0] = picked;
                    update.run();
                    ((TextView) page.getChildAt(3)).setText(picked.format(DateTimeFormatter.ofPattern("d MMMM", RU)));
                }));
        page.addView(day);
        button(page, "Готово", true, () -> {
            save.accept(date[0].atTime(hours.getValue(), minutes.getValue()).atZone(zone).toInstant().toEpochMilli());
            picker.dismiss();
        });
        update.run();
        ScrollView container = new ScrollView(this);
        container.setBackgroundColor(design.background);
        container.addView(page);
        design.applyInsets(picker.getWindow(), container);
        picker.setContentView(container);
        picker.show();
        picker.getWindow().setLayout(-1, -1);
        picker.getWindow().setStatusBarColor(design.background);
        picker.getWindow().setNavigationBarColor(design.background);
    }

    private android.widget.NumberPicker wheel(int maximum, int initial) {
        android.widget.NumberPicker wheel = new android.widget.NumberPicker(dialogContext());
        wheel.setMinValue(0);
        wheel.setMaxValue(maximum);
        wheel.setValue(initial);
        wheel.setWrapSelectorWheel(true);
        wheel.setFormatter(value -> String.format(RU, "%02d", value));
        wheel.setDescendantFocusability(android.view.ViewGroup.FOCUS_BLOCK_DESCENDANTS);
        if (Build.VERSION.SDK_INT >= 29) {
            wheel.setTextColor(design.text);
            wheel.setTextSize(dp(32));
            wheel.setSelectionDividerHeight(0);
        }
        return wheel;
    }

    private static boolean flag(DocumentSnapshot document, String field) {
        return Boolean.TRUE.equals(document.getBoolean(field));
    }

    private static String remaining(long time){
        long minutes=Math.max(1,(time-System.currentTimeMillis()+59999)/60000);
        long days=minutes/1440,hours=minutes/60%24;
        if(days>0)return "Через "+days+" д"+(hours>0?" "+hours+" ч":"");
        if(hours>0)return "Через "+hours+" ч"+(minutes%60>0?" "+minutes%60+" мин":"");
        return "Через "+minutes+" мин";
    }

    private static String dayNames(int mask) {
        if (mask == 127) return "Каждый день";
        if (mask == 31) return "Будни";
        List<String> labels = new ArrayList<>();
        for (int i = 0; i < 7; i++) if ((mask & (1 << i)) != 0) labels.add(Schedule.DAYS[i]);
        return String.join(", ", labels);
    }

    private static String format(long time, String pattern) { return format(time, pattern, ZoneId.systemDefault()); }

    private static String format(long time, String pattern, ZoneId zone) {
        return DateTimeFormatter.ofPattern(pattern, RU).withZone(zone).format(Instant.ofEpochMilli(time));
    }

    private static String capitalize(String value) {
        return value.isEmpty() ? value : value.substring(0, 1).toUpperCase(RU) + value.substring(1);
    }

    private void heading(String value) {
        TextView title = addText(content, value, 34, design.text, false);
        title.setPadding(0, dp(2), 0, dp(10));
        title.setTypeface(design.title);
        title.setLetterSpacing(-.045f);
    }

    private void section(String title, String action, Runnable callback) {
        LinearLayout row = row();
        row.setPadding(0, dp(12), 0, 0);
        TextView label = text(title, 20, design.text, true);
        if (design.style == 3) label.setTypeface(design.title);
        row.addView(label, new LinearLayout.LayoutParams(0, -2, 1));
        if (callback != null) {
            ImageView add = iconButton(R.drawable.ic_add, action, callback);
            add.setBackground(ripple(design.surface,30));
            row.addView(add,new LinearLayout.LayoutParams(dp(44),dp(44)));
        }
        content.addView(row);
    }

    private void addStatus(LinearLayout target, String value, boolean good) {
        TextView label = text(value, 11, good ? design.ok : design.accent, true);
        label.setPadding(dp(8), dp(4), dp(8), dp(4));
        label.setBackground(shape(good ? design.okBackground : design.soft, 32, 0));
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-2, -2);
        params.topMargin = dp(5);
        target.addView(label, params);
    }

    private void setting(LinearLayout target, String title, String value, Runnable action) {
        LinearLayout row = row();
        row.setMinimumHeight(dp(52));
        row.setBackground(ripple(design.surface, design.radius / 2));
        row.setOnClickListener(view -> { choiceAnchor = row; action.run(); choiceAnchor = null; });
        row.setFocusable(true);
        row.addView(text(title, 15, design.text, false), new LinearLayout.LayoutParams(0, -2, 1));
        TextView choice = text(value + "  ▾", 13, design.accent, true);
        choice.setGravity(Gravity.END);
        choice.setMaxWidth(Math.min(dp(200), getResources().getDisplayMetrics().widthPixels / 2));
        choice.setMaxLines(2);
        choice.setEllipsize(android.text.TextUtils.TruncateAt.END);
        row.addView(choice);
        target.addView(row);
    }

    private Switch styledSwitch() {
        Switch control = new Switch(this);
        GradientDrawable thumb = shape(design.dark ? 0xff151518 : 0xffffffff, 16, 0);
        thumb.setSize(dp(26), dp(26));
        GradientDrawable track = shape(design.accent, 16, 0);
        track.setSize(dp(54), dp(32));
        var knob = new android.graphics.drawable.LayerDrawable(new android.graphics.drawable.Drawable[]{thumb});
        knob.setLayerInset(0, 0, dp(3), 0, dp(3));
        var rail = new android.graphics.drawable.LayerDrawable(new android.graphics.drawable.Drawable[]{track});
        rail.setPadding(dp(3), 0, dp(3), 0);
        control.setThumbDrawable(knob);
        control.setThumbTintList(null);
        control.setTrackDrawable(rail);
        control.setTrackTintList(new ColorStateList(new int[][]{{android.R.attr.state_checked}, {}},
                new int[]{design.accent, design.dark ? 0xff57575f : 0xffcccccc}));
        control.setSwitchMinWidth(dp(54));
        control.setSplitTrack(false);
        control.setShowText(false);
        return control;
    }

    private void toggle(LinearLayout target, String title, boolean enabled, java.util.function.Consumer<Boolean> action) {
        Switch control = styledSwitch();
        control.setText(title);
        control.setTextColor(design.text);
        control.setMinHeight(dp(52));
        control.setTypeface(design.body);
        control.setTextSize(15);
        control.setSwitchPadding(dp(12));
        control.setChecked(enabled);
        control.setOnCheckedChangeListener((view, checked) -> action.accept(checked));
        target.addView(control);
    }

    private LinearLayout column() {
        LinearLayout column = new LinearLayout(this);
        column.setOrientation(LinearLayout.VERTICAL);
        return column;
    }

    private LinearLayout row() {
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        return row;
    }

    private LinearLayout card(LinearLayout parent) {
        LinearLayout panel = column();
        panel.setPadding(dp(16), dp(14), dp(16), dp(14));
        panel.setBackground(shape(design.surface, design.radius, design.line));
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
        params.topMargin = dp(12);
        parent.addView(panel, params);
        return panel;
    }

    private TextView text(String value, int size, int color, boolean bold) {
        TextView text = new TextView(this);
        text.setText(value);
        text.setTextSize(size);
        text.setTextColor(color);
        text.setPadding(0, dp(2), 0, dp(2));
        text.setTypeface(bold ? design.bold() : design.body);
        return text;
    }

    private TextView addText(LinearLayout target, String value, int size, int color, boolean bold) {
        TextView label = text(value, size, color, bold);
        target.addView(label, new LinearLayout.LayoutParams(-2, -2));
        return label;
    }

    private TextView smallButton(String value, boolean primary, Runnable action) {
        TextView button = text(value, 13, primary ? design.surface : design.accent, true);
        button.setPadding(dp(10), 0, dp(10), 0);
        button.setMinimumHeight(dp(44));
        button.setGravity(Gravity.CENTER);
        boolean destructive = value.startsWith("Удалить") || value.equals("Исключить") || value.startsWith("Выйти");
        int fill = primary ? (destructive ? design.danger : design.accent) : design.soft;
        if (destructive && !primary) button.setTextColor(design.danger);
        button.setBackground(ripple(fill, Math.max(12, design.radius * 5 / 8)));
        pressMotion(button);
        button.setFocusable(true);
        button.setOnClickListener(view -> action.run());
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-2, -2);
        params.topMargin = dp(5);
        params.setMarginEnd(dp(4));
        button.setLayoutParams(params);
        return button;
    }

    private ImageView iconButton(int icon, String description, Runnable action) {
        ImageView button = new ImageView(this);
        button.setImageResource(icon);
        button.setImageTintList(ColorStateList.valueOf(design.accent));
        button.setPadding(dp(11), dp(11), dp(11), dp(11));
        button.setBackground(ripple(design.soft, icon == R.drawable.ic_close || icon == R.drawable.ic_add ? 28 : 14));
        button.setFocusable(true);
        if (icon == R.drawable.ic_delete) button.setImageTintList(ColorStateList.valueOf(design.danger));
        if (icon == R.drawable.ic_close) {
            button.setImageTintList(ColorStateList.valueOf(design.text));
            button.setPadding(dp(13), dp(13), dp(13), dp(13));
        }
        button.setContentDescription(description);
        pressMotion(button);
        button.setOnClickListener(view -> action.run());
        return button;
    }

    private void pressMotion(View view) {
        if (!ValueAnimator.areAnimatorsEnabled()) return;
        StateListAnimator press = new StateListAnimator();
        press.addState(new int[]{android.R.attr.state_pressed}, scaleMotion(view, .96f, 85));
        press.addState(new int[]{}, scaleMotion(view, 1f, 115));
        view.setStateListAnimator(press);
    }

    private ObjectAnimator scaleMotion(View view, float scale, long duration) {
        return ObjectAnimator.ofPropertyValuesHolder(view,
                PropertyValuesHolder.ofFloat(View.SCALE_X, scale),
                PropertyValuesHolder.ofFloat(View.SCALE_Y, scale)).setDuration(duration);
    }

    private void animateIn(View view, int offset, long duration) {
        if (view == null || !ValueAnimator.areAnimatorsEnabled()) return;
        view.animate().cancel();
        view.setAlpha(.76f);
        view.setTranslationY(dp(offset));
        view.animate().alpha(1f).translationY(0).setDuration(duration)
                .setInterpolator(new android.view.animation.DecelerateInterpolator()).start();
    }

    private void button(LinearLayout target, String title, boolean primary, Runnable action) {
        TextView view = smallButton(title, primary, action);
        view.getLayoutParams().width = -1;
        int icon = title.startsWith("Отложить") ? R.drawable.ic_snooze
                : title.equals("Выключить звук") ? R.drawable.ic_stop : 0;
        if (icon != 0) {
            android.graphics.drawable.Drawable image = getDrawable(icon);
            if (image != null) {
                image.setBounds(0, 0, dp(20), dp(20));
                image.setTint(primary ? design.surface : design.accent);
                view.setCompoundDrawables(image, null, null, null);
                view.setCompoundDrawablePadding(dp(10));
            }
        }
        target.addView(view);
    }

    private GradientDrawable shape(int color, int radius, int border) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setColor(color);
        drawable.setCornerRadius(dp(radius));
        if (border != 0) drawable.setStroke(dp(1), border);
        return drawable;
    }

    private RippleDrawable ripple(int color, int radius) {
        return new RippleDrawable(ColorStateList.valueOf(design.dark ? 0x28ffffff : 0x22000000),
                shape(color, radius, 0), null);
    }

    private Context dialogContext() {
        return new ContextThemeWrapper(this, design.dark
                ? android.R.style.Theme_Material_Dialog_Alert : android.R.style.Theme_Material_Light_Dialog_Alert);
    }
    private EditText input(String hint, int max, int lines) {
        EditText input = new EditText(dialogContext());
        input.setHint(hint);
        input.setTextColor(design.text);
        input.setHintTextColor(design.muted);
        input.setTextSize(16);
        input.setPadding(dp(16), dp(13), dp(16), dp(13));
        input.setTypeface(design.body);
        input.setBackground(shape(design.surface, 14, design.line));
        input.setOnFocusChangeListener((view, focused) ->
                view.setBackground(shape(design.surface, 14, focused ? design.accent : design.line)));
        input.setMinHeight(dp(lines == 1 ? 54 : 80));
        LinearLayout.LayoutParams inputSpace = new LinearLayout.LayoutParams(-1, -2);
        inputSpace.topMargin = dp(10);
        input.setLayoutParams(inputSpace);
        input.setSingleLine(lines == 1);
        if (lines > 1) {
            input.setMinLines(lines);
            input.setMaxLines(5);
        }
        input.setGravity((lines == 1 ? Gravity.CENTER_VERTICAL : Gravity.TOP) | Gravity.START);
        input.setFilters(new InputFilter[]{new InputFilter.LengthFilter(max)});
        return input;
    }

    private Button editorButton(String label) {
        Button button = new Button(dialogContext());
        button.setText(label);
        button.setAllCaps(false);
        button.setTextColor(design.text);
        button.setTextSize(15);
        button.setTypeface(design.bold());
        button.setBackground(ripple(design.soft, 14));
        button.setMinHeight(dp(52));
        LinearLayout.LayoutParams size = new LinearLayout.LayoutParams(-1, dp(52));
        size.topMargin = dp(10);
        button.setLayoutParams(size);
        return button;
    }

    private CheckBox checkbox(String label, boolean enabled) {
        CheckBox button = new CheckBox(dialogContext());
        button.setText(label);
        button.setTextSize(14);
        button.setTypeface(design.body);
        button.setChecked(enabled);
        button.setMinHeight(dp(44));
        button.setTextColor(design.text);
        button.setButtonTintList(ColorStateList.valueOf(design.accent));
        return button;
    }

    private void fail(String message) {
        busy = false;
        issue = message;
        render(false);
    }

    private void tell(String message) { Toast.makeText(this, message, Toast.LENGTH_SHORT).show(); }
    private int dp(float value) { return Math.round(value * getResources().getDisplayMetrics().density); }

    private final class CalendarDial extends View {
        private final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG);
        private final java.util.Calendar time=java.util.Calendar.getInstance();
        CalendarDial(long at){super(MainActivity.this);showTime(at);setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);}
        void showTime(long at){time.setTimeInMillis(at);invalidate();}
        @Override protected void onDraw(Canvas canvas){
            float r=Math.min(getWidth(),getHeight())*.46f;canvas.translate(getWidth()/2f,getHeight()/2f);
            paint.setColor(design.heroText);paint.setStyle(Paint.Style.STROKE);paint.setStrokeWidth(dp(1));paint.setAlpha(100);
            canvas.drawCircle(0,0,r,paint);
            for(int i=0;i<60;i++){canvas.drawLine(0,-r*.92f,0,-r*(i%5==0?.76f:.86f),paint);canvas.rotate(6);}
            int minute=time.get(java.util.Calendar.MINUTE);paint.setAlpha(255);
            canvas.save();canvas.rotate(time.get(java.util.Calendar.HOUR)*30+minute*.5f);
            paint.setStrokeWidth(dp(2));canvas.drawLine(0,0,0,-r*.49f,paint);canvas.restore();
            canvas.rotate(minute*6);canvas.drawLine(0,0,0,-r*.72f,paint);
        }
    }
}
