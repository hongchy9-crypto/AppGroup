package com.mygroup.launcher;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.DragEvent;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.GridView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.text.Collator;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MainActivity extends Activity {

    static class AppInfo {
        String pkg;
        String label;
        Drawable icon;
        ApplicationInfo ai;
    }

    interface TextCallback {
        void done(String text);
    }

    private static final int BG = 0xFFF3F1EC, INK = 0xFF1C1B19, SUB = 0xFF6E6A64,
            CARD = 0xFFFFFFFF, FIELD = 0xFFE6E2DA, ACCENT = 0xFF2F5BEA, SEL_BG = 0xFFDCE4FD;

    private Store st;
    private PackageManager pm;
    private final Map<String, AppInfo> apps = new HashMap<>();
    private Store.Group current;   // 열려 있는 그룹 (null이면 그룹 목록)
    private String query = "";
    private boolean loaded, fetching;

    // 여러 개 선택
    private boolean selecting;
    private final Set<String> selected = new HashSet<>();
    private final List<AppInfo> shownApps = new ArrayList<>();
    private BaseAdapter appAdapter;
    private TextView selectBtn, actionCount;
    private LinearLayout actionBar;

    // 그룹 끌어서 옮기기
    private Store.Group dragGroup;
    private AppInfo dragApp;

    // 화면별 스크롤 위치 기억
    private String viewKey = "";
    private boolean dragMoved;
    private boolean dragTraveled;     // 손가락을 어느 정도 움직였는지
    private float dragStartX, dragStartY;
    private BaseAdapter groupAdapter;

    private TextView title, back, status;
    private EditText search;
    private GridView grid;                 // 지금 보이는 목록
    private GridView groupGrid, appGrid;   // 그룹 목록 / 앱 목록 (따로 두어 스크롤 위치 유지)

    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService loadExec = Executors.newSingleThreadExecutor();
    private final ExecutorService fetchExec = Executors.newSingleThreadExecutor();
    private final Collator collator = Collator.getInstance(Locale.KOREAN);

    // ---------- 화면 만들기 ----------

    @Override
    protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        st = new Store(this);
        pm = getPackageManager();

        getWindow().setStatusBarColor(BG);
        getWindow().setNavigationBarColor(BG);
        getWindow().getDecorView().setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(BG);
        root.setPadding(dp(16), dp(14), dp(16), 0);

        LinearLayout bar = new LinearLayout(this);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        back = label("←", 26, INK, true);
        back.setPadding(dp(4), dp(4), dp(14), dp(4));
        back.setOnClickListener(v -> goBack());
        title = label("내 앱 그룹", 26, INK, true);
        title.setSingleLine();
        title.setEllipsize(TextUtils.TruncateAt.END);
        TextView menu = label("⋮", 28, INK, true);
        menu.setPadding(dp(18), dp(4), dp(6), dp(4));
        menu.setOnClickListener(v -> showMainMenu());
        bar.addView(back);
        bar.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        selectBtn = label("선택", 15, ACCENT, true);
        selectBtn.setPadding(dp(12), dp(8), dp(4), dp(8));
        selectBtn.setOnClickListener(v -> {
            if (!selecting) {
                selecting = true;
                selected.clear();
                render();
            } else {
                toggleAllShown();
            }
        });
        bar.addView(selectBtn);
        bar.addView(menu);
        root.addView(bar);

        search = new EditText(this);
        search.setHint("앱 이름으로 찾기");
        search.setSingleLine();
        search.setTextSize(16);
        search.setBackground(round(FIELD, 14));
        search.setPadding(dp(16), dp(12), dp(16), dp(12));
        search.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) { }
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) { }
            @Override public void afterTextChanged(Editable e) {
                query = e.toString().trim();
                render();
            }
        });
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        slp.topMargin = dp(12);
        root.addView(search, slp);

        status = label("앱 목록 불러오는 중…", 13, SUB, false);
        status.setPadding(dp(4), dp(10), dp(4), dp(8));
        root.addView(status);

        groupGrid = makeGrid(2);
        appGrid = makeGrid(4);
        groupGrid.setOnDragListener((v, e) -> onGroupDrag(e));
        appGrid.setOnDragListener((v, e) -> onAppDrag(e));
        appGrid.setVisibility(View.GONE);
        root.addView(groupGrid, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        root.addView(appGrid, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        grid = groupGrid;

        // 여러 개 선택할 때 아래에 나타나는 막대
        actionBar = new LinearLayout(this);
        actionBar.setGravity(Gravity.CENTER_VERTICAL);
        actionBar.setBackground(round(INK, 18));
        actionBar.setPadding(dp(18), dp(10), dp(10), dp(10));
        actionCount = label("", 15, 0xFFFFFFFF, true);
        actionBar.addView(actionCount, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView cancel = label("취소", 15, 0xFFCFCBC4, true);
        cancel.setPadding(dp(12), dp(10), dp(12), dp(10));
        cancel.setOnClickListener(v -> exitSelect());
        actionBar.addView(cancel);
        TextView moveBtn = label("그룹으로 옮기기", 15, 0xFFFFFFFF, true);
        moveBtn.setBackground(round(ACCENT, 12));
        moveBtn.setPadding(dp(14), dp(10), dp(14), dp(10));
        moveBtn.setOnClickListener(v -> {
            if (selected.isEmpty()) toast("옮길 앱을 먼저 골라 주세요");
            else pickGroup(selectedApps());
        });
        actionBar.addView(moveBtn);
        LinearLayout.LayoutParams alp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        alp.bottomMargin = dp(12);
        actionBar.setVisibility(View.GONE);
        root.addView(actionBar, alp);

        setContentView(root);
        render();
    }

    @Override
    protected void onResume() {
        super.onResume();
        loadApps();
    }

    @Override
    public void onBackPressed() {
        if (selecting || query.length() > 0 || current != null) goBack();
        else super.onBackPressed();
    }

    private void goBack() {
        if (selecting) {
            exitSelect();
        } else if (query.length() > 0) {
            search.setText("");
        } else {
            current = null;
            render();
        }
    }

    // ---------- 설치된 앱 읽기 & 분류 ----------

    private void loadApps() {
        loadExec.execute(() -> {
            Intent i = new Intent(Intent.ACTION_MAIN);
            i.addCategory(Intent.CATEGORY_LAUNCHER);
            List<ResolveInfo> list = pm.queryIntentActivities(i, 0);
            Map<String, AppInfo> found = new HashMap<>();
            for (ResolveInfo ri : list) {
                String pkg = ri.activityInfo.packageName;
                if (pkg.equals(getPackageName()) || found.containsKey(pkg)) continue;
                AppInfo a = new AppInfo();
                a.pkg = pkg;
                a.label = String.valueOf(ri.loadLabel(pm));
                a.icon = ri.loadIcon(pm);
                a.ai = ri.activityInfo.applicationInfo;
                found.put(pkg, a);
            }
            ui.post(() -> {
                apps.clear();
                apps.putAll(found);
                loaded = true;
                sync();
                render();
                startFetch();
            });
        });
    }

    /** 지워진 앱은 빼고, 새로 설치된 앱은 그룹에 넣기 */
    private void sync() {
        for (Store.Group g : st.groups) g.apps.retainAll(apps.keySet());
        st.pinned.retainAll(apps.keySet());
        for (String pkg : apps.keySet()) {
            if (st.groupOf(pkg) == null) place(pkg);
        }
        st.cleanup();
        st.save();
    }

    private String autoCategory(String pkg) {
        String c = st.catCache.get(pkg);
        if (c == null || c.isEmpty()) {
            AppInfo a = apps.get(pkg);
            c = Categorizer.local(pkg, a == null ? null : a.ai);
        }
        if (st.blocked.contains(c)) c = Categorizer.OTHER;
        return c;
    }

    private void place(String pkg) {
        st.move(pkg, st.ensureCat(autoCategory(pkg)));
    }

    /** 플레이스토어에서 아직 확인 안 한 앱들의 카테고리 확인 */
    private void startFetch() {
        if (fetching) return;
        final List<String> todo = new ArrayList<>();
        for (String p : apps.keySet()) {
            if (!st.catCache.containsKey(p) && !Categorizer.isSystem(p)) todo.add(p);
        }
        if (todo.isEmpty()) {
            finishFetch();
            return;
        }
        fetching = true;
        final int total = todo.size();
        status.setText("플레이스토어 카테고리 확인 중… 0/" + total);
        fetchExec.execute(() -> {
            int done = 0;
            for (String p : todo) {
                final String result = Categorizer.fetch(p);
                done++;
                final int d = done;
                ui.post(() -> {
                    if (result != null) st.catCache.put(p, result);
                    status.setText("플레이스토어 카테고리 확인 중… " + d + "/" + total);
                });
            }
            ui.post(() -> {
                fetching = false;
                finishFetch();
            });
        });
    }

    private void finishFetch() {
        for (String pkg : apps.keySet()) {
            if (!st.pinned.contains(pkg)) place(pkg);
        }
        st.cleanup();
        if (!st.classified) {
            st.sortByCount();
            st.classified = true;
        }
        st.save();
        render();
    }

    // ---------- 화면 그리기 ----------

    private void render() {
        if (current != null && !st.groups.contains(current)) current = null;
        boolean searching = query.length() > 0;
        // 선택 중에는 검색창이 비어도 선택을 유지 (전체 앱 화면으로 보여 줌)
        boolean showingApps = searching || current != null || selecting;
        back.setVisibility(showingApps ? View.VISIBLE : View.GONE);
        selectBtn.setVisibility(showingApps && loaded ? View.VISIBLE : View.GONE);
        selectBtn.setText(selecting ? "전체 선택" : "선택");
        actionBar.setVisibility(selecting ? View.VISIBLE : View.GONE);
        actionCount.setText(selected.size() + "개 선택됨");

        if (searching) {
            title.setText("검색");
            String q = query.toLowerCase(Locale.ROOT);
            List<AppInfo> res = new ArrayList<>();
            for (AppInfo a : apps.values()) {
                if (a.label.toLowerCase(Locale.ROOT).contains(q)) res.add(a);
            }
            sortApps(res);
            showApps(res, "search");
            if (!fetching) status.setText(res.isEmpty() ? "찾는 앱이 없어요"
                    : selecting ? res.size() + "개 찾음 · 눌러서 선택 (검색어를 바꿔도 선택은 유지돼요)"
                    : res.size() + "개 찾음 · 누르면 실행, 오른쪽 위 '선택'으로 여러 개 옮기기");
        } else if (current == null && selecting) {
            title.setText("전체 앱");
            List<AppInfo> all = new ArrayList<>(apps.values());
            sortApps(all);
            showApps(all, "all");
            if (!fetching) status.setText("전체 " + all.size() + "개 · 눌러서 선택하거나 검색어를 입력해 찾아보세요");
        } else if (current == null) {
            title.setText("내 앱 그룹");
            showGroups();
            if (!fetching) status.setText(loaded
                    ? st.groups.size() + "개 그룹 · 길게 눌러 끌면 순서 변경, 그대로 떼면 편집"
                    : "앱 목록 불러오는 중…");
        } else {
            title.setText(current.name);
            List<AppInfo> list = appsOf(current);
            showApps(list, "g:" + current.id);
            if (!fetching) status.setText(list.isEmpty()
                    ? "비어 있어요 · 다른 그룹의 앱을 길게 눌러 이곳으로 옮겨 보세요"
                    : selecting ? list.size() + "개 앱 · 눌러서 선택"
                    : list.size() + "개 앱 · 길게 눌러 끌면 순서 변경, 그대로 떼면 메뉴");
        }
    }

    private List<AppInfo> appsOf(Store.Group g) {
        List<AppInfo> list = new ArrayList<>();
        for (String pkg : g.apps) {
            AppInfo a = apps.get(pkg);
            if (a != null) list.add(a);
        }
        if (!g.ordered) sortApps(list);  // 직접 순서를 정한 그룹은 그 순서대로
        return list;
    }

    private void sortApps(List<AppInfo> list) {
        Collections.sort(list, (x, y) -> collator.compare(x.label, y.label));
    }

    private GridView makeGrid(int columns) {
        GridView g = new GridView(this);
        g.setNumColumns(columns);
        g.setVerticalSpacing(dp(12));
        g.setHorizontalSpacing(dp(12));
        g.setStretchMode(GridView.STRETCH_COLUMN_WIDTH);
        g.setSelector(new ColorDrawable(Color.TRANSPARENT));
        g.setClipToPadding(false);
        g.setPadding(0, dp(2), 0, dp(28));
        return g;
    }

    private void showGroups() {
        grid = groupGrid;
        appGrid.setVisibility(View.GONE);
        groupGrid.setVisibility(View.VISIBLE);
        viewKey = "groups";
        if (groupAdapter != null) {
            groupAdapter.notifyDataSetChanged();  // 다시 그리기만 하므로 스크롤 위치 그대로
            return;
        }
        groupAdapter = new BaseAdapter() {
            @Override public int getCount() { return st.groups.size(); }
            @Override public Object getItem(int i) { return st.groups.get(i); }
            @Override public long getItemId(int i) { return i; }
            @Override public View getView(int i, View cv, ViewGroup parent) {
                Store.Group g = st.groups.get(i);
                View card = groupCard(g);
                if (g == dragGroup) card.setAlpha(0.35f);
                return card;
            }
        };
        groupGrid.setAdapter(groupAdapter);
        groupGrid.setOnItemClickListener((p, v, i, id) -> {
            current = st.groups.get(i);
            render();
        });
        // 길게 누르면 끌기 시작. 움직이지 않고 놓으면 편집 메뉴
        groupGrid.setOnItemLongClickListener((p, v, i, id) -> {
            Store.Group g = st.groups.get(i);
            dragGroup = g;
            dragMoved = false;
            v.startDragAndDrop(ClipData.newPlainText("group", g.name),
                    new View.DragShadowBuilder(v), g, 0);
            groupAdapter.notifyDataSetChanged();
            return true;
        });
    }

    private boolean onGroupDrag(DragEvent e) {
        if (dragGroup == null) return false;
        switch (e.getAction()) {
            case DragEvent.ACTION_DRAG_STARTED:
                dragStartX = e.getX();
                dragStartY = e.getY();
                dragTraveled = false;
                return true;
            case DragEvent.ACTION_DRAG_LOCATION: {
                int y = (int) e.getY();
                int edge = dp(70);
                if (y < edge) grid.smoothScrollBy(-dp(24), 60);
                else if (y > grid.getHeight() - edge) grid.smoothScrollBy(dp(24), 60);
                trackTravel(e);
                int pos = dropPosition(e, st.groups.size());
                int from = st.groups.indexOf(dragGroup);
                if (pos != AdapterView.INVALID_POSITION && from >= 0 && pos != from) {
                    st.groups.remove(from);
                    st.groups.add(pos, dragGroup);
                    dragMoved = true;
                    groupAdapter.notifyDataSetChanged();
                }
                return true;
            }
            case DragEvent.ACTION_DRAG_ENDED: {
                Store.Group g = dragGroup;
                boolean moved = dragMoved;
                dragGroup = null;
                dragMoved = false;
                if (moved) st.save();
                render();
                if (!moved && !dragTraveled) groupMenu(g);
                return true;
            }
            default:
                return true;
        }
    }

    private View groupCard(Store.Group g) {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setBackground(round(CARD, 20));
        c.setPadding(dp(14), dp(14), dp(14), dp(14));

        LinearLayout icons = new LinearLayout(this);
        icons.setGravity(Gravity.CENTER_VERTICAL);
        icons.setMinimumHeight(dp(32));
        List<AppInfo> list = appsOf(g);
        int n = Math.min(4, list.size());
        for (int k = 0; k < n; k++) {
            ImageView iv = new ImageView(this);
            iv.setImageDrawable(copy(list.get(k).icon));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(32), dp(32));
            lp.rightMargin = dp(6);
            icons.addView(iv, lp);
        }
        if (n == 0) icons.addView(label("비어 있음", 13, SUB, false));
        c.addView(icons);

        TextView name = label(g.name, 17, INK, true);
        name.setPadding(0, dp(12), 0, 0);
        name.setSingleLine();
        name.setEllipsize(TextUtils.TruncateAt.END);
        c.addView(name);
        c.addView(label(list.size() + "개", 13, SUB, false));
        return c;
    }

    private void showApps(final List<AppInfo> list, String key) {
        grid = appGrid;
        groupGrid.setVisibility(View.GONE);
        appGrid.setVisibility(View.VISIBLE);
        boolean sameView = key.equals(viewKey);
        viewKey = key;
        shownApps.clear();
        shownApps.addAll(list);
        if (appAdapter == null) {
            appAdapter = new BaseAdapter() {
                @Override public int getCount() { return shownApps.size(); }
                @Override public Object getItem(int i) { return shownApps.get(i); }
                @Override public long getItemId(int i) { return i; }
                @Override public View getView(int i, View cv, ViewGroup parent) {
                    AppInfo a = shownApps.get(i);
                    View tile = appTile(a);
                    if (a == dragApp) tile.setAlpha(0.35f);
                    return tile;
                }
            };
            appGrid.setAdapter(appAdapter);
            appGrid.setOnItemClickListener((p, v, i, id) -> {
                if (selecting) toggle(shownApps.get(i));
                else launch(shownApps.get(i));
            });
            appGrid.setOnItemLongClickListener((p, v, i, id) -> {
                AppInfo a = shownApps.get(i);
                if (selecting) {
                    toggle(a);
                } else if (current != null && query.isEmpty()) {
                    // 그룹 안: 길게 눌러 끌면 순서 변경, 그대로 떼면 메뉴
                    dragApp = a;
                    dragMoved = false;
                    v.startDragAndDrop(ClipData.newPlainText("app", a.pkg),
                            new View.DragShadowBuilder(v), a, 0);
                    appAdapter.notifyDataSetChanged();
                } else {
                    appMenu(a);
                }
                return true;
            });
        } else {
            appAdapter.notifyDataSetChanged();
            if (!sameView) appGrid.setSelection(0);  // 다른 그룹/검색으로 바뀌면 맨 위부터
        }
    }

    private void trackTravel(DragEvent e) {
        if (Math.hypot(e.getX() - dragStartX, e.getY() - dragStartY) > dp(24)) dragTraveled = true;
    }

    /** 손가락 아래 칸 번호. 마지막 항목 뒤의 빈 곳이면 '맨 끝'으로 본다 */
    private int dropPosition(DragEvent e, int count) {
        int x = (int) e.getX(), y = (int) e.getY();
        int pos = grid.pointToPosition(x, y);
        if (pos != AdapterView.INVALID_POSITION) return pos;
        int n = grid.getChildCount();
        if (n == 0 || grid.getLastVisiblePosition() != count - 1) return AdapterView.INVALID_POSITION;
        View last = grid.getChildAt(n - 1);
        boolean afterLast = y > last.getBottom() || (y >= last.getTop() && x > last.getRight());
        return afterLast ? count - 1 : AdapterView.INVALID_POSITION;
    }

    private boolean onAppDrag(DragEvent e) {
        if (dragApp == null) return false;
        switch (e.getAction()) {
            case DragEvent.ACTION_DRAG_STARTED:
                dragStartX = e.getX();
                dragStartY = e.getY();
                dragTraveled = false;
                return true;
            case DragEvent.ACTION_DRAG_LOCATION: {
                int y = (int) e.getY();
                int edge = dp(70);
                if (y < edge) grid.smoothScrollBy(-dp(24), 60);
                else if (y > grid.getHeight() - edge) grid.smoothScrollBy(dp(24), 60);
                trackTravel(e);
                int pos = dropPosition(e, shownApps.size());
                int from = shownApps.indexOf(dragApp);
                if (pos != AdapterView.INVALID_POSITION && from >= 0 && pos != from) {
                    shownApps.remove(from);
                    shownApps.add(pos, dragApp);
                    dragMoved = true;
                    appAdapter.notifyDataSetChanged();
                }
                return true;
            }
            case DragEvent.ACTION_DRAG_ENDED: {
                AppInfo a = dragApp;
                boolean moved = dragMoved;
                dragApp = null;
                dragMoved = false;
                if (moved && current != null) {
                    List<String> order = new ArrayList<>();
                    for (AppInfo x : shownApps) order.add(x.pkg);
                    for (String pkg : current.apps) if (!order.contains(pkg)) order.add(pkg);
                    current.apps.clear();
                    current.apps.addAll(order);
                    current.ordered = true;
                    st.save();
                }
                render();
                if (!moved && !dragTraveled) appMenu(a);
                return true;
            }
            default:
                return true;
        }
    }

    private View appTile(AppInfo a) {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setGravity(Gravity.CENTER_HORIZONTAL);
        c.setPadding(dp(2), dp(6), dp(2), dp(6));

        FrameLayout wrap = new FrameLayout(this);
        ImageView iv = new ImageView(this);
        iv.setImageDrawable(copy(a.icon));
        wrap.addView(iv, new FrameLayout.LayoutParams(dp(54), dp(54), Gravity.CENTER));
        if (selecting) {
            boolean on = selected.contains(a.pkg);
            if (on) c.setBackground(round(SEL_BG, 16));
            TextView badge = label(on ? "✓" : "", 12, 0xFFFFFFFF, true);
            badge.setGravity(Gravity.CENTER);
            GradientDrawable b = new GradientDrawable();
            b.setShape(GradientDrawable.OVAL);
            if (on) {
                b.setColor(ACCENT);
            } else {
                b.setColor(0xDDFFFFFF);
                b.setStroke(dp(2), SUB);
            }
            badge.setBackground(b);
            wrap.addView(badge, new FrameLayout.LayoutParams(dp(22), dp(22), Gravity.TOP | Gravity.END));
        }
        c.addView(wrap, new LinearLayout.LayoutParams(dp(60), dp(60)));

        TextView t = label(a.label, 12, INK, false);
        t.setGravity(Gravity.CENTER_HORIZONTAL);
        t.setMaxLines(2);
        t.setEllipsize(TextUtils.TruncateAt.END);
        t.setPadding(0, dp(4), 0, 0);
        c.addView(t);
        return c;
    }

    // ---------- 여러 개 선택 ----------

    private void toggle(AppInfo a) {
        if (!selected.remove(a.pkg)) selected.add(a.pkg);
        refreshSelection();
    }

    private void toggleAllShown() {
        boolean all = !shownApps.isEmpty();
        for (AppInfo a : shownApps) if (!selected.contains(a.pkg)) all = false;
        for (AppInfo a : shownApps) {
            if (all) selected.remove(a.pkg);
            else selected.add(a.pkg);
        }
        refreshSelection();
    }

    private void refreshSelection() {
        actionCount.setText(selected.size() + "개 선택됨");
        if (appAdapter != null) appAdapter.notifyDataSetChanged();
    }

    private void exitSelect() {
        selecting = false;
        selected.clear();
        render();
    }

    private List<AppInfo> selectedApps() {
        List<AppInfo> list = new ArrayList<>();
        for (String pkg : selected) {
            AppInfo a = apps.get(pkg);
            if (a != null) list.add(a);
        }
        sortApps(list);
        return list;
    }

    private void launch(AppInfo a) {
        Intent li = pm.getLaunchIntentForPackage(a.pkg);
        if (li == null) {
            toast("이 앱은 실행할 수 없어요");
            return;
        }
        li.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            startActivity(li);
        } catch (Exception e) {
            toast("이 앱은 실행할 수 없어요");
        }
    }

    // ---------- 편집 메뉴 ----------

    private void showMainMenu() {
        String[] items = {"새 그룹 만들기", "그룹을 앱 많은 순으로 정렬", "플레이스토어 기준으로 처음부터 다시 정리",
                "그룹 설정 백업 (파일로 저장)", "백업 불러오기"};
        new AlertDialog.Builder(this).setItems(items, (d, w) -> {
            if (w == 0) {
                askText("새 그룹 이름", "", name -> {
                    st.addCustom(name);
                    st.save();
                    render();
                    toast("'" + name + "' 그룹을 만들었어요. 앱을 길게 눌러 옮겨 보세요");
                });
            } else if (w == 1) {
                st.sortByCount();
                st.save();
                render();
            } else if (w == 3) {
                Intent i = new Intent(Intent.ACTION_CREATE_DOCUMENT);
                i.addCategory(Intent.CATEGORY_OPENABLE);
                i.setType("application/json");
                i.putExtra(Intent.EXTRA_TITLE, "앱그룹_백업.json");
                startActivityForResult(i, REQ_EXPORT);
            } else if (w == 4) {
                Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                i.addCategory(Intent.CATEGORY_OPENABLE);
                i.setType("*/*");
                startActivityForResult(i, REQ_IMPORT);
            } else {
                new AlertDialog.Builder(this)
                        .setTitle("처음부터 다시 정리할까요?")
                        .setMessage("직접 옮긴 앱, 바꾼 그룹 이름이 모두 초기화되고 플레이스토어 카테고리대로 다시 묶어요. 직접 만든 그룹은 빈 채로 남아요.")
                        .setPositiveButton("다시 정리", (d2, w2) -> {
                            st.pinned.clear();
                            st.blocked.clear();
                            st.groups.removeIf(g -> !g.custom);
                            for (Store.Group g : st.groups) g.apps.clear();
                            st.classified = false;
                            current = null;
                            finishFetch();
                        })
                        .setNegativeButton("취소", null)
                        .show();
            }
        }).show();
    }

    private static final int REQ_EXPORT = 1, REQ_IMPORT = 2;

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (res != RESULT_OK || data == null || data.getData() == null) return;
        Uri uri = data.getData();
        if (req == REQ_EXPORT) {
            try (OutputStream os = getContentResolver().openOutputStream(uri)) {
                os.write(st.toBackup().getBytes(StandardCharsets.UTF_8));
                toast("백업을 저장했어요 (그룹 " + st.groups.size() + "개)");
            } catch (Exception e) {
                toast("백업 저장에 실패했어요");
            }
        } else if (req == REQ_IMPORT) {
            try (InputStream is = getContentResolver().openInputStream(uri)) {
                ByteArrayOutputStream bo = new ByteArrayOutputStream();
                byte[] buf = new byte[8192];
                int n;
                while ((n = is.read(buf)) > 0) bo.write(buf, 0, n);
                String text = new String(bo.toByteArray(), StandardCharsets.UTF_8);
                if (st.fromBackup(text)) {
                    current = null;
                    if (loaded) sync();
                    render();
                    toast("백업을 불러왔어요 (그룹 " + st.groups.size() + "개)");
                } else {
                    toast("앱 그룹 백업 파일이 아니에요");
                }
            } catch (Exception e) {
                toast("백업 파일을 읽지 못했어요");
            }
        }
    }

    private void groupMenu(Store.Group g) {
        String[] items = {"이름 바꾸기", "몇 번째로 옮기기", "앞으로 옮기기", "뒤로 옮기기", "그룹 삭제", "안의 앱을 가나다순으로"};
        new AlertDialog.Builder(this).setTitle(g.name).setItems(items, (d, w) -> {
            int idx = st.groups.indexOf(g);
            if (w == 0) {
                askText("그룹 이름 바꾸기", g.name, name -> {
                    g.name = name;
                    st.save();
                    render();
                });
            } else if (w == 1) {
                pickPosition(g);
            } else if (w == 2 || w == 3) {
                int to = w == 2 ? idx - 1 : idx + 1;
                if (idx >= 0 && to >= 0 && to < st.groups.size()) {
                    Collections.swap(st.groups, idx, to);
                    st.save();
                    render();
                }
            } else if (w == 4) {
                deleteGroup(g);
            } else {
                g.ordered = false;
                st.save();
                render();
                toast("'" + g.name + "' 안의 앱을 가나다순으로 정렬했어요");
            }
        }).show();
    }

    private void pickPosition(Store.Group g) {
        int n = st.groups.size();
        int now = st.groups.indexOf(g);
        String[] spots = new String[n];
        for (int i = 0; i < n; i++) {
            spots[i] = (i + 1) + "번째" + (i == now ? "  (지금 위치)" : "  · " + st.groups.get(i).name + " 자리");
        }
        new AlertDialog.Builder(this).setTitle("'" + g.name + "' 몇 번째로?").setItems(spots, (d, w) -> {
            int from = st.groups.indexOf(g);
            if (from < 0 || w == from) return;
            st.groups.remove(from);
            st.groups.add(w, g);
            st.save();
            render();
            toast("'" + g.name + "' → " + (w + 1) + "번째");
        }).show();
    }

    private void deleteGroup(Store.Group g) {
        if (Categorizer.OTHER.equals(g.cat) && !g.apps.isEmpty()) {
            toast("'기타' 그룹은 안에 앱이 있으면 지울 수 없어요");
            return;
        }
        String msg = g.apps.isEmpty()
                ? "빈 그룹을 지울까요?"
                : "안에 있는 앱 " + g.apps.size() + "개는 '기타' 그룹으로 옮겨져요. (휴대폰에서 앱이 지워지지는 않아요)";
        new AlertDialog.Builder(this)
                .setTitle("'" + g.name + "' 그룹 삭제")
                .setMessage(msg)
                .setPositiveButton("삭제", (d, w) -> {
                    List<String> moved = new ArrayList<>(g.apps);
                    st.groups.remove(g);
                    if (g.cat != null) st.blocked.add(g.cat);
                    if (!moved.isEmpty()) {
                        Store.Group other = st.ensureCat(Categorizer.OTHER);
                        for (String pkg : moved) st.move(pkg, other);
                    }
                    st.save();
                    render();
                })
                .setNegativeButton("취소", null)
                .show();
    }

    /** 메뉴 맨 위: 아이콘 + 앱 이름 + 지금 들어 있는 그룹 */
    private View appTitle(AppInfo a) {
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(24), dp(20), dp(24), dp(8));
        ImageView iv = new ImageView(this);
        iv.setImageDrawable(copy(a.icon));
        row.addView(iv, new LinearLayout.LayoutParams(dp(44), dp(44)));
        LinearLayout texts = new LinearLayout(this);
        texts.setOrientation(LinearLayout.VERTICAL);
        texts.setPadding(dp(14), 0, 0, 0);
        TextView name = label(a.label, 18, INK, true);
        name.setSingleLine();
        name.setEllipsize(TextUtils.TruncateAt.END);
        texts.addView(name);
        Store.Group g = st.groupOf(a.pkg);
        TextView where = label("현재 그룹: " + (g == null ? "없음" : g.name), 14, ACCENT, true);
        where.setPadding(0, dp(2), 0, 0);
        texts.addView(where);
        row.addView(texts, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        return row;
    }

    private void appMenu(AppInfo a) {
        String[] items = {"다른 그룹으로 옮기기", "여러 개 선택하기", "플레이스토어에서 보기", "앱 정보 (삭제·권한)"};
        new AlertDialog.Builder(this).setCustomTitle(appTitle(a)).setItems(items, (d, w) -> {
            if (w == 0) {
                pickGroup(Collections.singletonList(a));
            } else if (w == 1) {
                selecting = true;
                selected.clear();
                selected.add(a.pkg);
                render();
            } else if (w == 2) {
                openPlay(a.pkg);
            } else {
                try {
                    startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                            Uri.parse("package:" + a.pkg)));
                } catch (Exception e) {
                    toast("앱 정보를 열 수 없어요");
                }
            }
        }).show();
    }

    private void pickGroup(List<AppInfo> list) {
        final List<Store.Group> gs = new ArrayList<>(st.groups);
        String[] names = new String[gs.size() + 1];
        Store.Group now = list.size() == 1 ? st.groupOf(list.get(0).pkg) : null;
        for (int i = 0; i < gs.size(); i++) {
            names[i] = gs.get(i).name + (gs.get(i) == now ? "  (현재 그룹)" : "");
        }
        names[gs.size()] = "＋ 새 그룹 만들어서 옮기기";
        String heading = list.size() == 1
                ? "'" + list.get(0).label + "' 옮길 그룹"
                : list.size() + "개 앱을 옮길 그룹";
        new AlertDialog.Builder(this).setTitle(heading).setItems(names, (d, w) -> {
            if (w == gs.size()) {
                askText("새 그룹 이름", "", name -> moveManually(list, st.addCustom(name)));
            } else {
                moveManually(list, gs.get(w));
            }
        }).show();
    }

    private void moveManually(List<AppInfo> list, Store.Group to) {
        for (AppInfo a : list) {
            st.move(a.pkg, to);
            st.pinned.add(a.pkg);
        }
        st.cleanup();
        st.save();
        selecting = false;
        selected.clear();
        render();
        toast(list.size() == 1
                ? "'" + list.get(0).label + "' → " + to.name
                : list.size() + "개 앱 → " + to.name);
    }

    private void openPlay(String pkg) {
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=" + pkg)));
        } catch (Exception e) {
            try {
                startActivity(new Intent(Intent.ACTION_VIEW,
                        Uri.parse("https://play.google.com/store/apps/details?id=" + pkg)));
            } catch (Exception ignored) {
                toast("플레이스토어를 열 수 없어요");
            }
        }
    }

    private void askText(String heading, String initial, TextCallback cb) {
        final EditText input = new EditText(this);
        input.setSingleLine();
        input.setText(initial);
        input.setSelection(input.getText().length());
        FrameLayout box = new FrameLayout(this);
        box.setPadding(dp(22), dp(8), dp(22), 0);
        box.addView(input);
        new AlertDialog.Builder(this)
                .setTitle(heading)
                .setView(box)
                .setPositiveButton("확인", (d, w) -> {
                    String s = input.getText().toString().trim();
                    if (s.isEmpty()) toast("이름을 입력해 주세요");
                    else cb.done(s);
                })
                .setNegativeButton("취소", null)
                .show();
    }

    // ---------- 작은 도우미 ----------

    private int dp(float v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v,
                getResources().getDisplayMetrics());
    }

    private GradientDrawable round(int color, float radius) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(dp(radius));
        return g;
    }

    private TextView label(String s, float size, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(size);
        t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        return t;
    }

    private Drawable copy(Drawable d) {
        Drawable.ConstantState cs = d.getConstantState();
        return cs != null ? cs.newDrawable(getResources()).mutate() : d;
    }

    private void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_SHORT).show();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        loadExec.shutdownNow();
        fetchExec.shutdownNow();
    }
}
