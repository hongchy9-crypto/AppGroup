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

import java.text.Collator;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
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
            CARD = 0xFFFFFFFF, FIELD = 0xFFE6E2DA;

    private Store st;
    private PackageManager pm;
    private final Map<String, AppInfo> apps = new HashMap<>();
    private Store.Group current;   // 열려 있는 그룹 (null이면 그룹 목록)
    private String query = "";
    private boolean loaded, fetching;

    // 그룹 끌어서 옮기기
    private Store.Group dragGroup;
    private boolean dragMoved;
    private BaseAdapter groupAdapter;

    private TextView title, back, status;
    private EditText search;
    private GridView grid;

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

        grid = new GridView(this);
        grid.setVerticalSpacing(dp(12));
        grid.setHorizontalSpacing(dp(12));
        grid.setStretchMode(GridView.STRETCH_COLUMN_WIDTH);
        grid.setSelector(new ColorDrawable(Color.TRANSPARENT));
        grid.setClipToPadding(false);
        grid.setPadding(0, dp(2), 0, dp(28));
        root.addView(grid, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        grid.setOnDragListener((v, e) -> onGroupDrag(e));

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
        if (query.length() > 0 || current != null) goBack();
        else super.onBackPressed();
    }

    private void goBack() {
        if (query.length() > 0) {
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
        back.setVisibility(searching || current != null ? View.VISIBLE : View.GONE);

        if (searching) {
            title.setText("검색");
            String q = query.toLowerCase(Locale.ROOT);
            List<AppInfo> res = new ArrayList<>();
            for (AppInfo a : apps.values()) {
                if (a.label.toLowerCase(Locale.ROOT).contains(q)) res.add(a);
            }
            sortApps(res);
            showApps(res);
            if (!fetching) status.setText(res.isEmpty() ? "찾는 앱이 없어요" : res.size() + "개 찾음 · 누르면 실행");
        } else if (current == null) {
            title.setText("내 앱 그룹");
            showGroups();
            if (!fetching) status.setText(loaded
                    ? st.groups.size() + "개 그룹 · 길게 눌러 끌면 순서 변경, 그대로 떼면 편집"
                    : "앱 목록 불러오는 중…");
        } else {
            title.setText(current.name);
            List<AppInfo> list = appsOf(current);
            showApps(list);
            if (!fetching) status.setText(list.isEmpty()
                    ? "비어 있어요 · 다른 그룹의 앱을 길게 눌러 이곳으로 옮겨 보세요"
                    : list.size() + "개 앱 · 앱을 길게 누르면 다른 그룹으로 이동");
        }
    }

    private List<AppInfo> appsOf(Store.Group g) {
        List<AppInfo> list = new ArrayList<>();
        for (String pkg : g.apps) {
            AppInfo a = apps.get(pkg);
            if (a != null) list.add(a);
        }
        sortApps(list);
        return list;
    }

    private void sortApps(List<AppInfo> list) {
        Collections.sort(list, (x, y) -> collator.compare(x.label, y.label));
    }

    private void showGroups() {
        grid.setNumColumns(2);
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
        grid.setAdapter(groupAdapter);
        grid.setOnItemClickListener((p, v, i, id) -> {
            current = st.groups.get(i);
            render();
        });
        // 길게 누르면 끌기 시작. 움직이지 않고 놓으면 편집 메뉴
        grid.setOnItemLongClickListener((p, v, i, id) -> {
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
            case DragEvent.ACTION_DRAG_LOCATION: {
                int y = (int) e.getY();
                int edge = dp(70);
                if (y < edge) grid.smoothScrollBy(-dp(24), 60);
                else if (y > grid.getHeight() - edge) grid.smoothScrollBy(dp(24), 60);
                int pos = grid.pointToPosition((int) e.getX(), y);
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
                if (!moved) groupMenu(g);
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

    private void showApps(final List<AppInfo> list) {
        grid.setNumColumns(4);
        grid.setAdapter(new BaseAdapter() {
            @Override public int getCount() { return list.size(); }
            @Override public Object getItem(int i) { return list.get(i); }
            @Override public long getItemId(int i) { return i; }
            @Override public View getView(int i, View cv, ViewGroup parent) { return appTile(list.get(i)); }
        });
        grid.setOnItemClickListener((p, v, i, id) -> launch(list.get(i)));
        grid.setOnItemLongClickListener((p, v, i, id) -> {
            appMenu(list.get(i));
            return true;
        });
    }

    private View appTile(AppInfo a) {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setGravity(Gravity.CENTER_HORIZONTAL);
        c.setPadding(dp(2), dp(6), dp(2), dp(6));
        ImageView iv = new ImageView(this);
        iv.setImageDrawable(copy(a.icon));
        c.addView(iv, new LinearLayout.LayoutParams(dp(54), dp(54)));
        TextView t = label(a.label, 12, INK, false);
        t.setGravity(Gravity.CENTER_HORIZONTAL);
        t.setMaxLines(2);
        t.setEllipsize(TextUtils.TruncateAt.END);
        t.setPadding(0, dp(6), 0, 0);
        c.addView(t);
        return c;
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
        String[] items = {"새 그룹 만들기", "그룹을 앱 많은 순으로 정렬", "플레이스토어 기준으로 처음부터 다시 정리"};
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

    private void groupMenu(Store.Group g) {
        String[] items = {"이름 바꾸기", "몇 번째로 옮기기", "앞으로 옮기기", "뒤로 옮기기", "그룹 삭제"};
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
            } else {
                deleteGroup(g);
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

    private void appMenu(AppInfo a) {
        String[] items = {"다른 그룹으로 옮기기", "플레이스토어에서 보기", "앱 정보 (삭제·권한)"};
        new AlertDialog.Builder(this).setTitle(a.label).setItems(items, (d, w) -> {
            if (w == 0) {
                pickGroup(a);
            } else if (w == 1) {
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

    private void pickGroup(AppInfo a) {
        final List<Store.Group> gs = new ArrayList<>(st.groups);
        String[] names = new String[gs.size() + 1];
        for (int i = 0; i < gs.size(); i++) names[i] = gs.get(i).name;
        names[gs.size()] = "＋ 새 그룹 만들어서 옮기기";
        new AlertDialog.Builder(this).setTitle("'" + a.label + "' 옮길 그룹").setItems(names, (d, w) -> {
            if (w == gs.size()) {
                askText("새 그룹 이름", "", name -> moveManually(a, st.addCustom(name)));
            } else {
                moveManually(a, gs.get(w));
            }
        }).show();
    }

    private void moveManually(AppInfo a, Store.Group to) {
        st.move(a.pkg, to);
        st.pinned.add(a.pkg);
        st.cleanup();
        st.save();
        render();
        toast("'" + a.label + "' → " + to.name);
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
