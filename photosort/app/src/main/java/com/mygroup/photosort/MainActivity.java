package com.mygroup.photosort;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.app.PendingIntent;
import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.Intent;
import android.content.IntentSender;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.StatFs;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.MediaStore;
import android.provider.Settings;
import android.text.TextUtils;
import android.text.format.DateFormat;
import android.text.format.Formatter;
import android.util.LruCache;
import android.util.Size;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.AdapterView;
import android.widget.BaseAdapter;
import android.widget.FrameLayout;
import android.widget.GridView;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import com.google.android.gms.tasks.Tasks;
import com.google.mlkit.vision.common.InputImage;
import com.google.mlkit.vision.face.Face;
import com.google.mlkit.vision.face.FaceDetection;
import com.google.mlkit.vision.face.FaceDetector;
import com.google.mlkit.vision.face.FaceDetectorOptions;
import com.google.mlkit.vision.label.ImageLabel;
import com.google.mlkit.vision.label.ImageLabeler;
import com.google.mlkit.vision.label.ImageLabeling;
import com.google.mlkit.vision.label.defaults.ImageLabelerOptions;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 사진 정리: 갤러리 사진을 캡처 / 받은 이미지 / 사람 / 자연 / 그 밖의 내 사진으로 나누고,
 * 고른 사진을 휴지통으로 옮기거나 되살린다.
 */
public class MainActivity extends Activity {

    // 분류 (번호가 곧 화면 순서)
    static final int SHOT = 0, DOWN = 1, PEOPLE = 2, NATURE = 3, MINE = 4, TRASH = 5;
    static final int PENDING = -1;   // 내가 찍은 사진인데 아직 분석 전
    static final int HOME = -2;

    static final String[] NAMES = {"캡처 화면", "다운로드·받은 이미지", "사람", "자연·풍경", "그 밖의 내 사진", "휴지통"};
    static final String[] DESCS = {
            "스크린샷, 화면 캡처",
            "다운로드, 카카오톡 등 카메라 폴더 밖의 이미지",
            "직접 찍은 사진 중 사람이 보이는 사진",
            "직접 찍은 사진 중 하늘·산·바다·꽃·나무·동물",
            "직접 찍은 사진 중 사람도 자연도 아닌 사진",
            "이 앱으로 지운 사진 · 30일 안에 되살릴 수 있어요"};
    static final int[] COLORS = {0xFFE5484D, 0xFFF08C00, 0xFF2F80ED, 0xFF2E9E5B, 0xFF7B61FF, 0xFF6B7280};

    private static final int BG = 0xFFF3F1EC, INK = 0xFF1C1B19, SUB = 0xFF6E6A64, CARD = 0xFFFFFFFF,
            CHIP = 0xFFE6E2DA, DANGER = 0xFFE5484D, OK_GREEN = 0xFF2E9E5B;

    private static final int REQ_PERM = 1, REQ_TRASH = 7, REQ_RESTORE = 8, REQ_DELETE = 9, REQ_EMPTY = 10;

    // ML Kit 이름표 (영어) → 분류
    private static final Set<String> PEOPLE_LABELS = new HashSet<>(Arrays.asList(
            "Person", "Selfie", "Crowd", "Baby", "Bride", "Team", "Child", "Smile", "Beard", "Toddler"));
    private static final Set<String> NATURE_LABELS = new HashSet<>(Arrays.asList(
            "Sky", "Cloud", "Mountain", "Plant", "Flower", "Tree", "Forest", "Lake", "River", "Sea", "Ocean",
            "Beach", "Sunset", "Waterfall", "Grass", "Leaf", "Garden", "Field", "Desert", "Snow", "Rock",
            "Park", "Lawn", "Moon", "Petal", "Rainbow", "Cliff", "Canyon", "Coast", "Island", "Vegetation",
            "Jungle", "Pond", "Wave", "Horizon", "Sand", "Volcano", "Glacier", "Lighthouse",
            "Dog", "Cat", "Bird", "Animal", "Butterfly", "Insect", "Fish", "Horse", "Pet"));

    static class Photo {
        long id;
        Uri uri;
        String name, path, folder;
        long size, modified, taken;
        volatile int cat = PENDING;
        volatile int kind = PENDING;   // 그림 분석 결과: PEOPLE / NATURE / MINE (캡처는 분석 안 함)
    }

    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService scanExec = Executors.newSingleThreadExecutor();
    private final ExecutorService thumbExec = Executors.newFixedThreadPool(3);
    private LruCache<Long, Bitmap> thumbs;

    // 화면(UI 스레드)에서 쓰는 목록
    private final List<Photo> photos = new ArrayList<>();
    private final List<Photo> trashed = new ArrayList<>();
    private boolean loaded, scanning, partialAccess;
    private int analyzed, toAnalyze;

    // 분석 스레드에서만 쓰는 저장값: 사진 id → "수정시각:분류"
    private final HashMap<Long, String> cache = new HashMap<>();
    private boolean cacheLoaded;
    private volatile int scanGen;
    private volatile boolean destroyed;

    // 현재 화면
    private int mode = HOME;
    private String folder;                 // 폴더 거르기 (null = 전체)
    private int kindFilter = ALL_KINDS;    // 받은 이미지 종류 거르기
    static final int ALL_KINDS = -3;
    private final Set<Long> selected = new HashSet<>();
    private final List<Photo> shown = new ArrayList<>();
    private GridAdapter adapter;
    private TextView gridTitle, selectAllBtn, actionBtn, rangeBtn, hintView;
    // 범위 선택: '범위 선택'을 켠 뒤 처음 누른 사진 ~ 다음에 누른 사진 사이를 모두 고름
    private boolean rangeMode;
    private long rangeStartId = -1;
    private LinearLayout chipRow, kindRow;

    // ───────────────────────── 시작 ─────────────────────────

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        Window w = getWindow();
        w.setStatusBarColor(BG);
        w.setNavigationBarColor(BG);
        w.getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
                | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);
        int mem = (int) (Runtime.getRuntime().maxMemory() / 1024 / 8);
        thumbs = new LruCache<Long, Bitmap>(mem) {
            @Override
            protected int sizeOf(Long k, Bitmap v) {
                return v.getByteCount() / 1024;
            }
        };
        checkAccessAndStart();
    }

    @Override
    protected void onResume() {
        super.onResume();
        // 설정에서 권한을 바꾸고 돌아온 경우
        int before = accessLevel();
        if (loaded && before == 0) showPermissionScreen();
        else if (!loaded && before > 0) checkAccessAndStart();
        else if (loaded && (before == 1) != partialAccess) {
            partialAccess = before == 1;
            startScan();
        }
    }

    @Override
    protected void onDestroy() {
        destroyed = true;
        scanGen++;
        scanExec.shutdownNow();
        thumbExec.shutdownNow();
        super.onDestroy();
    }

    @Override
    public void onBackPressed() {
        if (mode != HOME) showHome();
        else super.onBackPressed();
    }

    /** 0 = 권한 없음, 1 = 일부 사진만, 2 = 전체 */
    private int accessLevel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (checkSelfPermission(Manifest.permission.READ_MEDIA_IMAGES) == PackageManager.PERMISSION_GRANTED)
                return 2;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE
                    && checkSelfPermission(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
                    == PackageManager.PERMISSION_GRANTED)
                return 1;
            return 0;
        }
        return checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE)
                == PackageManager.PERMISSION_GRANTED ? 2 : 0;
    }

    private void checkAccessAndStart() {
        int lv = accessLevel();
        if (lv == 0) {
            showPermissionScreen();
            return;
        }
        partialAccess = lv == 1;
        showHome();
        startScan();
    }

    private void askPermission() {
        String[] perms;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
            perms = new String[]{Manifest.permission.READ_MEDIA_IMAGES,
                    Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED};
        else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU)
            perms = new String[]{Manifest.permission.READ_MEDIA_IMAGES};
        else
            perms = new String[]{Manifest.permission.READ_EXTERNAL_STORAGE};
        requestPermissions(perms, REQ_PERM);
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] p, int[] r) {
        super.onRequestPermissionsResult(code, p, r);
        if (code == REQ_PERM) checkAccessAndStart();
    }

    private void openAppSettings() {
        Intent i = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.fromParts("package", getPackageName(), null));
        startActivity(i);
    }

    private void showPermissionScreen() {
        mode = HOME;
        loaded = false;
        scanGen++;
        adapter = null;
        LinearLayout root = column();
        root.setGravity(Gravity.CENTER);
        root.setPadding(dp(32), dp(32), dp(32), dp(32));
        root.addView(text("사진 정리", 28, INK, true));
        TextView t = text("갤러리의 사진을 캡처, 받은 이미지, 사람, 자연으로 나누려면 사진을 볼 수 있는 권한이 필요해요.\n\n"
                + "사진은 휴대폰 안에서만 분석하고 어디로도 보내지 않아요.", 15, SUB, false);
        t.setGravity(Gravity.CENTER);
        t.setPadding(0, dp(16), 0, dp(28));
        root.addView(t);
        root.addView(button("사진 접근 허용", 0xFF2F80ED, v -> askPermission()));
        TextView s = text("허용 창이 안 뜨면: 설정에서 직접 허용", 14, SUB, false);
        s.setPadding(dp(8), dp(20), dp(8), dp(8));
        s.setOnClickListener(v -> openAppSettings());
        root.addView(s);
        setContentView(root);
    }

    // ───────────────────────── 불러오기와 분석 ─────────────────────────

    private void startScan() {
        final int gen = ++scanGen;
        scanning = true;
        loaded = true;
        refresh();
        scanExec.execute(() -> {
            if (gen != scanGen) return;
            loadCache();
            final List<Photo> list = queryPhotos(false);
            final List<Photo> tr = queryPhotos(true);
            int pend = 0;
            for (Photo p : list) {
                p.cat = categoryByPath(p);
                if (p.cat == SHOT) continue;
                String c = cache.get(p.id);
                String prefix = p.modified + ":";
                if (c != null && c.startsWith(prefix)) {
                    try {
                        p.kind = Integer.parseInt(c.substring(prefix.length()));
                    } catch (NumberFormatException ignored) {
                    }
                }
                if (p.kind == PENDING) pend++;
                else if (p.cat == PENDING) p.cat = p.kind;
            }
            final int fp = pend;
            ui.post(() -> {
                if (gen != scanGen) return;
                photos.clear();
                photos.addAll(list);
                trashed.clear();
                trashed.addAll(tr);
                Set<Long> alive = new HashSet<>();
                for (Photo p : (mode == TRASH ? tr : list)) alive.add(p.id);
                selected.retainAll(alive);
                toAnalyze = fp;
                analyzed = 0;
                refresh();
                if (afterLoad != null) {
                    Runnable r = afterLoad;
                    afterLoad = null;
                    r.run();
                }
            });
            if (fp > 0) analyze(list, gen);
            ui.post(() -> {
                if (gen != scanGen) return;
                scanning = false;
                refresh();
            });
        });
    }

    private static final String[] PROJ = {
            MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME,
            MediaStore.MediaColumns.RELATIVE_PATH, MediaStore.MediaColumns.BUCKET_DISPLAY_NAME,
            MediaStore.MediaColumns.SIZE, MediaStore.MediaColumns.DATE_MODIFIED,
            MediaStore.MediaColumns.DATE_ADDED, MediaStore.MediaColumns.DATE_TAKEN};

    private List<Photo> queryPhotos(boolean trash) {
        List<Photo> out = new ArrayList<>();
        Uri base = MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL);
        Bundle args = new Bundle();
        args.putString(ContentResolver.QUERY_ARG_SQL_SORT_ORDER, MediaStore.MediaColumns.DATE_ADDED + " DESC");
        if (trash) args.putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, MediaStore.MATCH_ONLY);
        try (Cursor c = getContentResolver().query(base, PROJ, args, null)) {
            if (c == null) return out;
            while (c.moveToNext()) {
                Photo p = new Photo();
                p.id = c.getLong(0);
                p.uri = ContentUris.withAppendedId(base, p.id);
                p.name = c.getString(1);
                p.path = c.getString(2);
                p.folder = c.getString(3);
                if (TextUtils.isEmpty(p.folder)) p.folder = "기타";
                p.size = c.getLong(4);
                p.modified = c.getLong(5);
                long added = c.getLong(6) * 1000L;
                p.taken = c.isNull(7) ? added : c.getLong(7);
                if (p.taken <= 0) p.taken = added;
                if (trash) p.cat = TRASH;
                out.add(p);
            }
        } catch (Exception e) {
            // 권한이 막 바뀐 경우 등: 빈 목록
        }
        return out;
    }

    /** 폴더 이름으로 알 수 있는 분류. 카메라 폴더(DCIM)의 사진은 PENDING (그림을 보고 나눔) */
    static int categoryByPath(Photo p) {
        String path = p.path == null ? "" : p.path.toLowerCase(Locale.ROOT);
        String name = p.name == null ? "" : p.name.toLowerCase(Locale.ROOT);
        if (path.contains("screenshot") || path.contains("스크린샷") || path.contains("캡처")
                || path.contains("capture") || path.contains("screen")
                || name.startsWith("screenshot") || name.startsWith("스크린샷")
                || name.startsWith("screen_") || name.startsWith("capture"))
            return SHOT;
        if (path.startsWith("dcim/")) return PENDING;
        return DOWN;
    }

    private void analyze(List<Photo> list, int gen) {
        ImageLabeler labeler = null;
        FaceDetector faces = null;
        int done = 0;
        long lastPost = 0;
        try {
            labeler = ImageLabeling.getClient(ImageLabelerOptions.DEFAULT_OPTIONS);
            faces = FaceDetection.getClient(new FaceDetectorOptions.Builder()
                    .setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_FAST)
                    .setMinFaceSize(0.1f)
                    .build());
            // 내가 찍은 사진 먼저, 그다음 받은 이미지
            List<Photo> order = new ArrayList<>();
            for (Photo p : list) if (p.kind == PENDING && p.cat == PENDING) order.add(p);
            for (Photo p : list) if (p.kind == PENDING && p.cat == DOWN) order.add(p);
            for (Photo p : order) {
                if (gen != scanGen || destroyed) break;
                int c = MINE;
                try {
                    Bitmap bmp = getContentResolver().loadThumbnail(p.uri, new Size(640, 640), null);
                    InputImage img = InputImage.fromBitmap(bmp, 0);
                    List<Face> f = Tasks.await(faces.process(img));
                    if (!f.isEmpty()) c = PEOPLE;
                    else c = judge(Tasks.await(labeler.process(img)));
                } catch (Exception e) {
                    c = MINE;
                }
                p.kind = c;
                if (p.cat == PENDING) p.cat = c;
                cache.put(p.id, p.modified + ":" + c);
                done++;
                if (done % 50 == 0) saveCache();
                long now = SystemClock.uptimeMillis();
                if (now - lastPost > 500) {
                    lastPost = now;
                    final int d = done;
                    ui.post(() -> {
                        if (gen != scanGen) return;
                        analyzed = d;
                        refresh();
                    });
                }
            }
        } catch (Exception e) {
            // 분석 도구를 못 띄운 경우: 남은 사진은 '그 밖의 내 사진'
            for (Photo p : list) {
                if (p.cat == SHOT) continue;
                if (p.kind == PENDING) p.kind = MINE;
                if (p.cat == PENDING) p.cat = MINE;
            }
        } finally {
            try {
                if (labeler != null) labeler.close();
                if (faces != null) faces.close();
            } catch (Exception ignored) {
            }
            saveCache();
        }
        final int d = done;
        ui.post(() -> {
            if (gen == scanGen) analyzed = d;
        });
    }

    static int judge(List<ImageLabel> labels) {
        float nature = 0;
        for (ImageLabel l : labels) {
            String t = l.getText();
            float conf = l.getConfidence();
            if (PEOPLE_LABELS.contains(t) && conf >= 0.75f) return PEOPLE;
            if (NATURE_LABELS.contains(t)) nature = Math.max(nature, conf);
        }
        return nature >= 0.7f ? NATURE : MINE;
    }

    private void loadCache() {
        if (cacheLoaded) return;
        cacheLoaded = true;
        File f = new File(getFilesDir(), "labels.txt");
        if (!f.exists()) return;
        try (FileInputStream in = new FileInputStream(f)) {
            byte[] buf = new byte[(int) f.length()];
            int off = 0, n;
            while (off < buf.length && (n = in.read(buf, off, buf.length - off)) > 0) off += n;
            for (String line : new String(buf, 0, off, StandardCharsets.UTF_8).split("\n")) {
                int i = line.indexOf(',');
                if (i <= 0) continue;
                try {
                    cache.put(Long.parseLong(line.substring(0, i)), line.substring(i + 1).trim());
                } catch (NumberFormatException ignored) {
                }
            }
        } catch (Exception ignored) {
        }
    }

    private void saveCache() {
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<Long, String> e : cache.entrySet())
            sb.append(e.getKey()).append(',').append(e.getValue()).append('\n');
        File tmp = new File(getFilesDir(), "labels.tmp");
        try (FileOutputStream out = new FileOutputStream(tmp)) {
            out.write(sb.toString().getBytes(StandardCharsets.UTF_8));
        } catch (Exception e) {
            return;
        }
        //noinspection ResultOfMethodCallIgnored
        tmp.renameTo(new File(getFilesDir(), "labels.txt"));
    }

    // ───────────────────────── 화면 갱신 ─────────────────────────

    private void refresh() {
        if (destroyed || !loaded) return;
        if (dragging) {           // 끌어서 고르는 중에는 목록을 바꾸지 않음
            refreshAfterDrag = true;
            return;
        }
        if (mode == HOME) showHome();
        else updateGrid();
    }

    private List<Photo> inCategory(int cat) {
        if (cat == TRASH) return new ArrayList<>(trashed);
        List<Photo> out = new ArrayList<>();
        for (Photo p : photos) if (p.cat == cat) out.add(p);
        return out;
    }

    private void showHome() {
        mode = HOME;
        dragging = false;
        gridView = null;
        folder = null;
        selected.clear();
        adapter = null;

        int[] count = new int[6];
        long[] bytes = new long[6];
        int pending = 0;
        downKinds = new int[3];
        for (Photo p : photos) {
            if (p.cat != SHOT && p.kind == PENDING) pending++;
            if (p.cat == DOWN && p.kind != PENDING) downKinds[kindIndex(p.kind)]++;
            if (p.cat >= 0 && p.cat < 6) {
                count[p.cat]++;
                bytes[p.cat] += p.size;
            }
        }
        for (Photo p : trashed) {
            count[TRASH]++;
            bytes[TRASH] += p.size;
        }

        LinearLayout col = column();
        col.setPadding(dp(18), dp(22), dp(18), dp(28));

        LinearLayout head = new LinearLayout(this);
        head.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = text("사진 정리", 28, INK, true);
        head.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
        TextView again = text("다시 읽기", 14, 0xFF2F80ED, true);
        again.setPadding(dp(12), dp(8), dp(4), dp(8));
        again.setOnClickListener(v -> startScan());
        head.addView(again);
        col.addView(head);

        String status;
        if (photos.isEmpty() && scanning) status = "사진을 읽는 중…";
        else {
            status = "사진 " + String.format(Locale.KOREA, "%,d", photos.size()) + "장";
            if (pending > 0) status += " · " + String.format(Locale.KOREA, "%,d", pending) + "장 분석 중";
            else if (!scanning) status += " · 분류 완료";
        }
        TextView st = text(status, 14, SUB, false);
        st.setPadding(0, dp(4), 0, 0);
        col.addView(st);
        long free = freeSpace();
        if (free > 0) {
            TextView fs = text("휴대폰 남은 공간 " + sizeText(free), 14, SUB, false);
            fs.setPadding(0, dp(2), 0, dp(8));
            col.addView(fs);
        }

        if (pending > 0 && toAnalyze > 0) {
            ProgressBar pb = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
            pb.setMax(toAnalyze);
            pb.setProgress(Math.min(analyzed, toAnalyze));
            col.addView(pb, new LinearLayout.LayoutParams(-1, dp(10)));
            TextView tip = text("처음 한 번만 오래 걸려요. 분석한 사진은 기억해 둡니다.", 12, SUB, false);
            tip.setPadding(0, dp(2), 0, dp(6));
            col.addView(tip);
        }

        if (partialAccess) {
            TextView warn = text("일부 사진만 허용되어 있어요. 눌러서 설정 → 권한 → 사진에서 '모두 허용'을 고르면 전체를 정리할 수 있어요.",
                    13, 0xFF8A4B00, false);
            warn.setBackground(round(0xFFFFF1DB, 12));
            warn.setPadding(dp(14), dp(12), dp(14), dp(12));
            warn.setOnClickListener(v -> openAppSettings());
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
            lp.topMargin = dp(8);
            col.addView(warn, lp);
        }

        col.addView(section("지워도 될 것 같은 이미지"));
        col.addView(card(SHOT, count, bytes));
        col.addView(card(DOWN, count, bytes));
        col.addView(section("내가 찍은 사진"));
        col.addView(card(PEOPLE, count, bytes));
        col.addView(card(NATURE, count, bytes));
        col.addView(card(MINE, count, bytes));
        col.addView(section("되살리기"));
        col.addView(card(TRASH, count, bytes));
        if (!trashed.isEmpty()) {
            TextView empty = button("휴지통 비우기 · " + sizeText(bytes[TRASH]) + " 확보",
                    DANGER, v -> confirmEmptyTrash());
            col.addView(empty, new LinearLayout.LayoutParams(-1, dp(52)));
        }

        TextView foot = text("사진을 눌러 고르고, 길게 누른 채 끌면 여러 장을 한 번에 고를 수 있어요.\n길게 눌렀다 그대로 떼면 크게 보기.\n지운 사진은 휴지통에 30일 동안 남아 있어요.",
                13, SUB, false);
        foot.setPadding(dp(4), dp(18), dp(4), 0);
        col.addView(foot);

        ScrollView sv = new ScrollView(this);
        sv.setBackgroundColor(BG);
        sv.addView(col);
        setContentView(sv);
    }

    private TextView section(String s) {
        TextView t = text(s, 13, SUB, true);
        t.setPadding(dp(4), dp(22), 0, dp(8));
        return t;
    }

    private int[] downKinds = new int[3];

    static int kindIndex(int kind) {
        return kind == PEOPLE ? 0 : kind == NATURE ? 1 : 2;
    }

    private View card(int cat, int[] count, long[] bytes) {
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setBackground(round(CARD, 16));
        row.setPadding(dp(14), dp(14), dp(16), dp(14));

        TextView dot = text(NAMES[cat].substring(0, 1), 17, Color.WHITE, true);
        dot.setGravity(Gravity.CENTER);
        dot.setBackground(round(COLORS[cat], 12));
        row.addView(dot, new LinearLayout.LayoutParams(dp(42), dp(42)));

        LinearLayout mid = column();
        mid.setPadding(dp(14), 0, dp(8), 0);
        mid.addView(text(NAMES[cat], 17, INK, true));
        String desc = DESCS[cat];
        if (cat == DOWN && downKinds[0] + downKinds[1] + downKinds[2] > 0)
            desc += String.format(Locale.KOREA, "\n사람 %,d · 자연 %,d · 그 외 %,d",
                    downKinds[0], downKinds[1], downKinds[2]);
        TextView d = text(desc, 13, SUB, false);
        d.setPadding(0, dp(2), 0, 0);
        mid.addView(d);
        row.addView(mid, new LinearLayout.LayoutParams(0, -2, 1));

        LinearLayout right = column();
        right.setGravity(Gravity.END);
        right.addView(text(String.format(Locale.KOREA, "%,d장", count[cat]), 17, INK, true));
        if (bytes[cat] > 0) right.addView(text(sizeText(bytes[cat]), 12, SUB, false));
        row.addView(right);

        row.setOnClickListener(v -> showGrid(cat));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.bottomMargin = dp(10);
        row.setLayoutParams(lp);
        return row;
    }

    // ───────────────────────── 사진 격자 ─────────────────────────

    private void showGrid(int cat) {
        mode = cat;
        folder = null;
        kindFilter = ALL_KINDS;
        selected.clear();

        LinearLayout root = column();
        root.setBackgroundColor(BG);

        LinearLayout bar = new LinearLayout(this);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(dp(6), dp(8), dp(10), dp(4));
        TextView back = text("←", 24, INK, false);
        back.setPadding(dp(12), dp(4), dp(12), dp(4));
        back.setOnClickListener(v -> showHome());
        bar.addView(back);
        gridTitle = text("", 19, INK, true);
        gridTitle.setSingleLine(true);
        gridTitle.setEllipsize(TextUtils.TruncateAt.END);
        bar.addView(gridTitle, new LinearLayout.LayoutParams(0, -2, 1));
        rangeMode = false;
        rangeStartId = -1;
        rangeBtn = text("범위 선택", 14, 0xFF2F80ED, true);
        rangeBtn.setPadding(dp(12), dp(7), dp(12), dp(7));
        rangeBtn.setOnClickListener(v -> {
            rangeMode = !rangeMode;
            rangeStartId = -1;
            adapter.notifyDataSetChanged();
            updateBars();
        });
        bar.addView(rangeBtn);
        selectAllBtn = text("전체 선택", 14, 0xFF2F80ED, true);
        selectAllBtn.setPadding(dp(10), dp(8), dp(6), dp(8));
        selectAllBtn.setOnClickListener(v -> toggleSelectAll());
        bar.addView(selectAllBtn);
        root.addView(bar);

        TextView hint = text(cat == TRASH
                ? "눌러서 고르기 · 길게 누른 채 끌면 여러 장 · 길게 눌렀다 떼면 크게 보기"
                : "눌러서 고르기 · 길게 누른 채 끌면 여러 장 · 길게 눌렀다 떼면 크게 보기", 13, SUB, false);
        hint.setPadding(dp(18), 0, dp(18), dp(6));
        hintView = hint;
        defaultHint = hint.getText().toString();
        root.addView(hint);

        // 폴더별로 거르기 (캡처, 받은 이미지)
        kindRow = null;
        if (cat == DOWN) {
            HorizontalScrollView ks = new HorizontalScrollView(this);
            ks.setHorizontalScrollBarEnabled(false);
            kindRow = new LinearLayout(this);
            kindRow.setPadding(dp(14), dp(2), dp(14), dp(6));
            ks.addView(kindRow);
            root.addView(ks);
        }
        chipRow = null;
        if (cat == SHOT || cat == DOWN) {
            HorizontalScrollView hs = new HorizontalScrollView(this);
            hs.setHorizontalScrollBarEnabled(false);
            chipRow = new LinearLayout(this);
            chipRow.setPadding(dp(14), dp(2), dp(14), dp(8));
            hs.addView(chipRow);
            root.addView(hs);
        }

        GridView grid = new GridView(this);
        gridView = grid;
        dragging = false;
        grid.setNumColumns(4);
        grid.setHorizontalSpacing(dp(2));
        grid.setVerticalSpacing(dp(2));
        grid.setStretchMode(GridView.STRETCH_COLUMN_WIDTH);
        grid.setPadding(dp(2), 0, dp(2), 0);
        grid.setClipToPadding(false);
        adapter = new GridAdapter();
        grid.setAdapter(adapter);
        grid.setOnItemClickListener((parent, view, pos, id) -> {
            Photo p = shown.get(pos);
            if (rangeMode) {
                rangeTap(pos);
                return;
            }
            if (!selected.remove(p.id)) selected.add(p.id);
            adapter.notifyDataSetChanged();
            updateBars();
        });
        // 길게 누르기: 그대로 떼면 크게 보기, 끌면 지나간 사진을 한꺼번에 고르기
        grid.setOnItemLongClickListener((parent, view, pos, id) -> {
            dragging = true;
            dragMoved = false;
            dragStart = dragLast = pos;
            dragBase = new HashSet<>(selected);
            dragTarget = !selected.contains(shown.get(pos).id);
            view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
            if (grid.getParent() != null) grid.getParent().requestDisallowInterceptTouchEvent(true);
            return true;
        });
        grid.setOnTouchListener((v, e) -> {
            if (!dragging) return false;
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_MOVE:
                    dragX = e.getX();
                    dragY = e.getY();
                    dragTo();
                    startAutoScroll();
                    return true;
                case MotionEvent.ACTION_UP:
                    endDrag(e, true);
                    return true;
                case MotionEvent.ACTION_CANCEL:
                    endDrag(e, false);
                    return true;
                default:
                    return true;
            }
        });
        root.addView(grid, new LinearLayout.LayoutParams(-1, 0, 1));

        actionBtn = button("", cat == TRASH ? INK : DANGER, v -> askHowToRemove());
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, dp(54));
        lp.setMargins(dp(14), dp(10), dp(14), dp(14));
        root.addView(actionBtn, lp);

        setContentView(root);
        updateGrid();
    }

    // ───── 끌어서 여러 장 고르기 ─────
    private GridView gridView;
    private boolean dragging, dragMoved, dragTarget, refreshAfterDrag, autoScrolling;
    private int dragStart, dragLast;
    private float dragX, dragY;
    private Set<Long> dragBase = new HashSet<>();

    private void dragTo() {
        if (!dragging || gridView == null) return;
        int h = gridView.getHeight(), w = gridView.getWidth();
        int x = (int) Math.max(0, Math.min(w - 1, dragX));
        int y = (int) Math.max(0, Math.min(h - 1, dragY));
        int pos = gridView.pointToPosition(x, y);
        if (pos == AdapterView.INVALID_POSITION || pos == dragLast || pos >= shown.size()) return;
        dragLast = pos;
        if (pos != dragStart) dragMoved = true;
        if (!dragMoved) return;
        // 처음 누른 칸부터 지금 칸까지: 처음 칸이 안 골라져 있었으면 모두 고르고, 골라져 있었으면 모두 풀기
        selected.clear();
        selected.addAll(dragBase);
        int a = Math.min(dragStart, pos), b = Math.max(dragStart, pos);
        for (int i = a; i <= b; i++) {
            long id = shown.get(i).id;
            if (dragTarget) selected.add(id);
            else selected.remove(id);
        }
        adapter.notifyDataSetChanged();
        updateBars();
    }

    private final Runnable autoScroll = new Runnable() {
        @Override
        public void run() {
            if (!dragging || gridView == null) {
                autoScrolling = false;
                return;
            }
            int h = gridView.getHeight(), edge = dp(64);
            int dy = 0;
            if (dragY < edge) dy = -(int) Math.min(dp(28), (edge - dragY) / 3 + dp(2));
            else if (dragY > h - edge) dy = (int) Math.min(dp(28), (dragY - (h - edge)) / 3 + dp(2));
            if (dy == 0) {
                autoScrolling = false;
                return;
            }
            gridView.scrollListBy(dy);
            dragTo();
            ui.postDelayed(this, 16);
        }
    };

    private void startAutoScroll() {
        if (autoScrolling || gridView == null) return;
        int h = gridView.getHeight(), edge = dp(64);
        if (dragY < edge || dragY > h - edge) {
            autoScrolling = true;
            ui.post(autoScroll);
        }
    }

    private void endDrag(MotionEvent e, boolean released) {
        boolean moved = dragMoved;
        int start = dragStart;
        dragging = false;
        autoScrolling = false;
        ui.removeCallbacks(autoScroll);
        // 그리드의 눌림 상태 풀어 주기
        MotionEvent c = MotionEvent.obtain(e);
        c.setAction(MotionEvent.ACTION_CANCEL);
        gridView.onTouchEvent(c);
        c.recycle();
        if (released && !moved && start >= 0 && start < shown.size()) preview(shown.get(start));
        if (refreshAfterDrag) {
            refreshAfterDrag = false;
            refresh();
        }
    }

    private void updateGrid() {
        if (adapter == null) return;
        List<Photo> all = inCategory(mode);

        if (kindRow != null) {
            int[] k = new int[3];
            int waiting = 0;
            for (Photo p : all) {
                if (p.kind == PENDING) waiting++;
                else k[kindIndex(p.kind)]++;
            }
            kindRow.removeAllViews();
            kindRow.addView(kindChip("모두 " + all.size(), ALL_KINDS));
            kindRow.addView(kindChip("사람 " + k[0], PEOPLE));
            kindRow.addView(kindChip("자연 " + k[1], NATURE));
            kindRow.addView(kindChip("그 외 " + k[2], MINE));
            if (waiting > 0) {
                TextView w = text("분석 중 " + waiting, 13, SUB, false);
                w.setPadding(dp(8), dp(7), dp(8), dp(7));
                kindRow.addView(w);
            }
            List<Photo> f = new ArrayList<>();
            for (Photo p : all) if (kindFilter == ALL_KINDS || p.kind == kindFilter) f.add(p);
            all = f;
        }

        if (chipRow != null) {
            LinkedHashMap<String, Integer> folders = new LinkedHashMap<>();
            for (Photo p : all) {
                Integer n = folders.get(p.folder);
                folders.put(p.folder, n == null ? 1 : n + 1);
            }
            if (folder != null && !folders.containsKey(folder)) folder = null;
            chipRow.removeAllViews();
            chipRow.addView(chip("모든 폴더 " + all.size(), folder == null, null));
            List<Map.Entry<String, Integer>> es = new ArrayList<>(folders.entrySet());
            es.sort((a, b) -> b.getValue() - a.getValue());
            for (Map.Entry<String, Integer> e : es)
                chipRow.addView(chip(e.getKey() + " " + e.getValue(), e.getKey().equals(folder), e.getKey()));
        }

        shown.clear();
        for (Photo p : all) if (folder == null || folder.equals(p.folder)) shown.add(p);
        adapter.notifyDataSetChanged();
        gridTitle.setText(NAMES[mode] + "  " + String.format(Locale.KOREA, "%,d", shown.size()));
        updateBars();
    }

    private TextView kindChip(String label, int kind) {
        boolean on = kindFilter == kind;
        TextView c = text(label, 13, on ? Color.WHITE : INK, on);
        c.setBackground(round(on ? 0xFF2F80ED : CHIP, 18));
        c.setPadding(dp(14), dp(7), dp(14), dp(7));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
        lp.rightMargin = dp(6);
        c.setLayoutParams(lp);
        c.setOnClickListener(v -> {
            kindFilter = kind;
            folder = null;
            selected.clear();
            cancelRange();
            updateGrid();
        });
        return c;
    }

    private TextView chip(String label, boolean on, String key) {
        TextView c = text(label, 13, on ? Color.WHITE : INK, on);
        c.setBackground(round(on ? INK : CHIP, 18));
        c.setPadding(dp(14), dp(7), dp(14), dp(7));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
        lp.rightMargin = dp(6);
        c.setLayoutParams(lp);
        c.setOnClickListener(v -> {
            folder = key;
            selected.clear();
            cancelRange();
            updateGrid();
        });
        return c;
    }

    private void updateBars() {
        if (actionBtn == null) return;
        int n = selected.size();
        boolean all = n > 0 && n == shown.size();
        selectAllBtn.setText(all ? "선택 해제" : "전체 선택");
        if (rangeBtn != null) {
            rangeBtn.setText(rangeMode ? "범위 취소" : "범위 선택");
            rangeBtn.setTextColor(rangeMode ? Color.WHITE : 0xFF2F80ED);
            rangeBtn.setBackground(rangeMode ? round(0xFF2F80ED, 16) : null);
        }
        if (hintView != null) {
            if (!rangeMode) {
                hintView.setText(defaultHint);
                hintView.setTextColor(SUB);
            } else {
                hintView.setText(rangeStartId < 0
                        ? "① 범위의 첫 사진을 누르세요"
                        : "② 범위의 마지막 사진을 누르세요 → 사이의 사진이 모두 골라져요");
                hintView.setTextColor(0xFF2F80ED);
            }
        }
        if (mode == TRASH) actionBtn.setText(n == 0 ? "사진을 고르세요" : n + "장 되살리기 / 영구 삭제");
        else actionBtn.setText(n == 0 ? "지울 사진을 고르세요" : n + "장 지우기");
        actionBtn.setEnabled(n > 0);
        actionBtn.setAlpha(n > 0 ? 1f : 0.45f);
    }

    private String defaultHint = "";

    /** 범위 선택 중 사진을 눌렀을 때: 첫 번째는 시작, 두 번째는 끝 → 사이를 모두 고름 */
    private void rangeTap(int pos) {
        int start = -1;
        if (rangeStartId >= 0)
            for (int i = 0; i < shown.size(); i++) if (shown.get(i).id == rangeStartId) start = i;
        if (start < 0) {
            rangeStartId = shown.get(pos).id;
            selected.add(rangeStartId);
        } else {
            int a = Math.min(start, pos), b = Math.max(start, pos);
            for (int i = a; i <= b; i++) selected.add(shown.get(i).id);
            rangeMode = false;
            rangeStartId = -1;
            Toast.makeText(this, (b - a + 1) + "장을 한꺼번에 골랐어요 (모두 " + selected.size() + "장)",
                    Toast.LENGTH_SHORT).show();
        }
        adapter.notifyDataSetChanged();
        updateBars();
    }

    private void cancelRange() {
        rangeMode = false;
        rangeStartId = -1;
    }

    private void toggleSelectAll() {
        cancelRange();
        if (!selected.isEmpty() && selected.size() == shown.size()) selected.clear();
        else for (Photo p : shown) selected.add(p.id);
        adapter.notifyDataSetChanged();
        updateBars();
    }

    private class GridAdapter extends BaseAdapter {
        @Override
        public int getCount() {
            return shown.size();
        }

        @Override
        public Object getItem(int i) {
            return shown.get(i);
        }

        @Override
        public long getItemId(int i) {
            return shown.get(i).id;
        }

        @Override
        public View getView(int pos, View cv, ViewGroup parent) {
            Tile t = cv instanceof Tile ? (Tile) cv : new Tile();
            Photo p = shown.get(pos);
            t.bind(p, selected.contains(p.id), rangeMode && p.id == rangeStartId);
            return t;
        }
    }

    private GradientDrawable startFrame() {
        GradientDrawable g = new GradientDrawable();
        g.setColor(Color.TRANSPARENT);
        g.setStroke(dp(3), 0xFF2F80ED);
        return g;
    }

    /** 정사각형 사진 칸 */
    private class Tile extends FrameLayout {
        final ImageView img;
        final TextView check, label, startBadge;
        final View dim;
        long boundId = -1;

        Tile() {
            super(MainActivity.this);
            setBackgroundColor(0xFFDDD9D1);
            img = new ImageView(MainActivity.this);
            img.setScaleType(ImageView.ScaleType.CENTER_CROP);
            addView(img, new LayoutParams(-1, -1));
            label = text("", 10, SUB, false);
            label.setGravity(Gravity.CENTER);
            label.setPadding(dp(4), dp(4), dp(4), dp(4));
            addView(label, new LayoutParams(-1, -1));
            dim = new View(MainActivity.this);
            dim.setBackgroundColor(0x55000000);
            addView(dim, new LayoutParams(-1, -1));
            check = text("✓", 14, Color.WHITE, true);
            check.setGravity(Gravity.CENTER);
            LayoutParams lp = new LayoutParams(dp(24), dp(24), Gravity.TOP | Gravity.END);
            lp.setMargins(0, dp(5), dp(5), 0);
            addView(check, lp);
            startBadge = text("시작", 11, Color.WHITE, true);
            startBadge.setBackground(round(0xFF2F80ED, 8));
            startBadge.setPadding(dp(6), dp(2), dp(6), dp(2));
            LayoutParams bl = new LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.START);
            bl.setMargins(dp(5), 0, 0, dp(5));
            addView(startBadge, bl);
        }

        @Override
        protected void onMeasure(int w, int h) {
            super.onMeasure(w, w);
        }

        void bind(Photo p, boolean sel, boolean isStart) {
            dim.setVisibility(sel ? VISIBLE : GONE);
            startBadge.setVisibility(isStart ? VISIBLE : GONE);
            setForeground(isStart ? startFrame() : null);
            GradientDrawable g = new GradientDrawable();
            g.setShape(GradientDrawable.OVAL);
            g.setColor(sel ? (mode == TRASH ? OK_GREEN : DANGER) : 0x33000000);
            g.setStroke(dp(2), Color.WHITE);
            check.setBackground(g);
            check.setText(sel ? "✓" : "");
            if (boundId == p.id) return;
            boundId = p.id;
            label.setText("");
            Bitmap b = thumbs.get(p.id);
            if (b != null) {
                img.setImageBitmap(b);
                return;
            }
            img.setImageDrawable(null);
            final long want = p.id;
            try {
                thumbExec.execute(() -> {
                    if (boundId != want || destroyed) return;
                    Bitmap bm = null;
                    try {
                        bm = getContentResolver().loadThumbnail(p.uri, new Size(256, 256), null);
                        thumbs.put(want, bm);
                    } catch (Exception ignored) {
                    }
                    final Bitmap fb = bm;
                    ui.post(() -> {
                        if (boundId != want) return;
                        if (fb != null) img.setImageBitmap(fb);
                        else label.setText(p.name);
                    });
                });
            } catch (Exception ignored) {
            }
        }
    }

    private void preview(Photo p) {
        Dialog d = new Dialog(this, android.R.style.Theme_Black_NoTitleBar_Fullscreen);
        LinearLayout col = column();
        col.setBackgroundColor(Color.BLACK);
        ImageView iv = new ImageView(this);
        iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
        col.addView(iv, new LinearLayout.LayoutParams(-1, 0, 1));
        String info = DateFormat.format("yyyy.MM.dd HH:mm", new Date(p.taken)) + " · "
                + sizeText(p.size) + "\n" + (p.path == null ? "" : p.path) + p.name;
        TextView t = text(info, 13, 0xFFCCCCCC, false);
        t.setPadding(dp(16), dp(12), dp(16), dp(20));
        col.addView(t);
        col.setOnClickListener(v -> d.dismiss());
        iv.setOnClickListener(v -> d.dismiss());
        d.setContentView(col);
        d.show();
        Bitmap small = thumbs.get(p.id);
        if (small != null) iv.setImageBitmap(small);
        thumbExec.execute(() -> {
            try {
                Bitmap big = getContentResolver().loadThumbnail(p.uri, new Size(1600, 1600), null);
                ui.post(() -> {
                    if (d.isShowing()) iv.setImageBitmap(big);
                });
            } catch (Exception ignored) {
            }
        });
    }

    // ───────────────────────── 휴지통 ─────────────────────────

    private List<Uri> selectedUris() {
        List<Uri> uris = new ArrayList<>();
        for (Photo p : shown) if (selected.contains(p.id)) uris.add(p.uri);
        return uris;
    }

    /** 지우는 방식 고르기: 휴지통 / 영구 삭제 (휴지통 화면에서는 되살리기 / 영구 삭제) */
    private void askHowToRemove() {
        int n = selected.size();
        if (n == 0) return;
        boolean inTrash = mode == TRASH;
        String[] items = inTrash
                ? new String[]{"되살리기 (갤러리로 돌려놓기)", "영구 삭제 (되살릴 수 없음)"}
                : new String[]{"휴지통으로 (30일 안에 되살리기 가능)", "영구 삭제 (되살릴 수 없음)"};
        new AlertDialog.Builder(this)
                .setTitle(n + "장을 어떻게 할까요?")
                .setItems(items, (d, which) -> {
                    if (which == 0) moveSelected(inTrash);
                    else confirmDeleteForever(n);
                })
                .setNegativeButton("취소", null)
                .show();
    }

    private void confirmDeleteForever(int n) {
        new AlertDialog.Builder(this)
                .setTitle(n + "장을 영구 삭제할까요?")
                .setMessage("영구 삭제한 사진은 되살릴 수 없어요.")
                .setPositiveButton("영구 삭제", (d, w) -> deleteSelectedForever())
                .setNegativeButton("취소", null)
                .show();
    }

    /** 용량 글자: 조금만 지워도 숫자가 바뀌게 자세히 (예: 2.04GB, 845MB) */
    static String sizeText(long b) {
        if (b < 0) b = 0;
        double mb = b / 1048576.0;
        if (mb >= 1024) return String.format(Locale.KOREA, "%.2fGB", mb / 1024);
        if (mb >= 10) return String.format(Locale.KOREA, "%,dMB", Math.round(mb));
        if (mb >= 1) return String.format(Locale.KOREA, "%.1fMB", mb);
        return String.format(Locale.KOREA, "%,dKB", Math.max(1, Math.round(b / 1024.0)));
    }

    private Runnable afterLoad;

    /** 휴대폰 남은 공간 (사진이 있는 내부 저장소) */
    private long freeSpace() {
        try {
            return new StatFs(Environment.getDataDirectory().getPath()).getAvailableBytes();
        } catch (Exception e) {
            return -1;
        }
    }

    private void confirmEmptyTrash() {
        int n = trashed.size();
        long bytes = 0;
        for (Photo p : trashed) bytes += p.size;
        new AlertDialog.Builder(this)
                .setTitle("휴지통을 비울까요?")
                .setMessage("휴지통의 " + n + "장(" + sizeText(bytes)
                        + ")을 영구 삭제해요. 되살릴 수 없어요.")
                .setPositiveButton("비우기", (d, w) -> emptyTrash())
                .setNegativeButton("취소", null)
                .show();
    }

    private final Set<Long> emptyIds = new HashSet<>();

    private void emptyTrash() {
        emptyIds.clear();
        List<Uri> uris = new ArrayList<>();
        for (Photo p : trashed) {
            if (uris.size() >= 2000) break;   // 한 번에 너무 많으면 안드로이드가 거절할 수 있음
            uris.add(p.uri);
            emptyIds.add(p.id);
        }
        if (uris.isEmpty()) return;
        try {
            PendingIntent pi = MediaStore.createDeleteRequest(getContentResolver(), uris);
            freeBefore = freeSpace();
            startIntentSenderForResult(pi.getIntentSender(), REQ_EMPTY, null, 0, 0, 0);
        } catch (IntentSender.SendIntentException | RuntimeException e) {
            Toast.makeText(this, "비우지 못했어요: " + e.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    private long freeBefore = -1;

    /** 지운 뒤 다시 읽어서: 정말 사라졌는지, 공간이 얼마나 늘었는지 알려 줌 */
    private void reportDeletion(Set<Long> ids, long before) {
        afterLoad = () -> {
            int left = 0;
            for (Photo p : photos) if (ids.contains(p.id)) left++;
            for (Photo p : trashed) if (ids.contains(p.id)) left++;
            int done = ids.size() - left;
            long after = freeSpace();
            StringBuilder m = new StringBuilder();
            m.append(done).append("장을 영구 삭제했어요.");
            if (before > 0 && after > 0) {
                long gained = after - before;
                m.append("\n\n늘어난 공간: ")
                        .append(gained > 0 ? sizeText(gained) : "0 (아직 반영 안 됨)")
                        .append("\n휴대폰 남은 공간: ").append(sizeText(after));
            }
            if (left > 0)
                m.append("\n\n").append(left).append("장은 지워지지 않고 남아 있어요. 다시 시도해 주세요.");
            if (before > 0 && after > 0 && after - before <= 0 && done > 0)
                m.append("\n\n갤러리 앱(예: 삼성 갤러리)에 따로 휴지통이 있으면 그곳도 비워야 공간이 늘어날 수 있어요.");
            new AlertDialog.Builder(this)
                    .setTitle("지우기 결과")
                    .setMessage(m.toString())
                    .setPositiveButton("확인", null)
                    .show();
        };
    }

    private void deleteSelectedForever() {
        List<Uri> uris = selectedUris();
        if (uris.isEmpty()) return;
        try {
            PendingIntent pi = MediaStore.createDeleteRequest(getContentResolver(), uris);
            freeBefore = freeSpace();
            startIntentSenderForResult(pi.getIntentSender(), REQ_DELETE, null, 0, 0, 0);
        } catch (IntentSender.SendIntentException | RuntimeException e) {
            Toast.makeText(this, "지우지 못했어요: " + e.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    private void moveSelected(boolean restore) {
        List<Uri> uris = selectedUris();
        if (uris.isEmpty()) return;
        try {
            PendingIntent pi = MediaStore.createTrashRequest(getContentResolver(), uris, !restore);
            startIntentSenderForResult(pi.getIntentSender(), restore ? REQ_RESTORE : REQ_TRASH,
                    null, 0, 0, 0);
        } catch (IntentSender.SendIntentException | RuntimeException e) {
            Toast.makeText(this, "옮기지 못했어요: " + e.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req != REQ_TRASH && req != REQ_RESTORE && req != REQ_DELETE && req != REQ_EMPTY) return;
        if (res != RESULT_OK) return;
        if (req == REQ_EMPTY) {
            // 홈 화면은 새로 그릴 때 선택을 비우므로, 비울 목록은 따로 기억해 둔 것을 씀
            selected.clear();
            selected.addAll(emptyIds);
            req = REQ_DELETE;
        }
        int n = selected.size();
        // 화면에서 바로 반영하고, 갤러리 내용은 다시 읽기
        if (req == REQ_TRASH) {
            List<Photo> moved = new ArrayList<>();
            for (Photo p : photos) if (selected.contains(p.id)) moved.add(p);
            photos.removeAll(moved);
            long mb = 0;
            for (Photo p : moved) {
                p.cat = TRASH;
                mb += p.size;
            }
            trashed.addAll(0, moved);
            Toast.makeText(this, n + "장(" + sizeText(mb) + ")을 휴지통으로 옮겼어요.\n휴지통을 비워야 휴대폰 공간이 늘어나요",
                    Toast.LENGTH_LONG).show();
        } else if (req == REQ_DELETE) {
            List<Photo> gone = new ArrayList<>();
            for (Photo p : photos) if (selected.contains(p.id)) gone.add(p);
            photos.removeAll(gone);
            gone.clear();
            for (Photo p : trashed) if (selected.contains(p.id)) gone.add(p);
            trashed.removeAll(gone);
            reportDeletion(new HashSet<>(selected), freeBefore);
        } else {
            List<Photo> back = new ArrayList<>();
            for (Photo p : trashed) if (selected.contains(p.id)) back.add(p);
            trashed.removeAll(back);
            Toast.makeText(this, n + "장을 되살렸어요", Toast.LENGTH_SHORT).show();
        }
        selected.clear();
        refresh();
        startScan();
    }

    // ───────────────────────── 작은 도우미 ─────────────────────────

    private int dp(float v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics());
    }

    private LinearLayout column() {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        return l;
    }

    private TextView text(String s, float sp, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        return t;
    }

    private GradientDrawable round(int color, float radiusDp) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(dp(radiusDp));
        return g;
    }

    private TextView button(String label, int color, View.OnClickListener l) {
        TextView b = text(label, 16, Color.WHITE, true);
        b.setGravity(Gravity.CENTER);
        b.setBackground(round(color, 14));
        b.setPadding(dp(20), dp(14), dp(20), dp(14));
        b.setOnClickListener(l);
        return b;
    }
}
