package com.mygroup.launcher;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** 그룹과 설정을 휴대폰 안에 저장하는 곳 */
public class Store {

    public static class Group {
        String id;
        String name;     // 화면에 보이는 이름 (바꿀 수 있음)
        String cat;      // 자동 분류 카테고리 (직접 만든 그룹은 null)
        boolean custom;  // 직접 만든 그룹인지
        boolean ordered; // 앱 순서를 직접 정했는지 (아니면 가나다순)
        final List<String> apps = new ArrayList<>();
    }

    final List<Group> groups = new ArrayList<>();
    /** 사용자가 직접 옮긴 앱 (자동 분류가 다시 옮기지 않음) */
    final Set<String> pinned = new HashSet<>();
    /** 사용자가 지운 자동 카테고리 (다시 만들지 않음) */
    final Set<String> blocked = new HashSet<>();
    /** 플레이스토어에서 확인한 카테고리 (앱 → 카테고리, 못 찾으면 "") */
    final Map<String, String> catCache = new HashMap<>();
    boolean classified;

    private final SharedPreferences sp;

    Store(Context c) {
        sp = c.getSharedPreferences("app_groups", Context.MODE_PRIVATE);
        load();
    }

    private void load() {
        try {
            groups.addAll(parseGroups(new JSONArray(sp.getString("groups", "[]"))));
            readSet("pinned", pinned);
            readSet("blocked", blocked);
            JSONObject c = new JSONObject(sp.getString("cat", "{}"));
            Iterator<String> it = c.keys();
            while (it.hasNext()) {
                String k = it.next();
                catCache.put(k, c.getString(k));
            }
        } catch (JSONException e) {
            groups.clear();
        }
        classified = sp.getBoolean("classified", false);
    }

    private static List<Group> parseGroups(JSONArray a) throws JSONException {
        List<Group> out = new ArrayList<>();
        for (int i = 0; i < a.length(); i++) {
            JSONObject o = a.getJSONObject(i);
            Group g = new Group();
            g.id = o.optString("id", UUID.randomUUID().toString());
            g.name = o.getString("name");
            g.cat = o.has("cat") ? o.getString("cat") : null;
            g.custom = o.optBoolean("custom", false);
            g.ordered = o.optBoolean("ordered", false);
            JSONArray p = o.optJSONArray("apps");
            if (p != null) {
                for (int j = 0; j < p.length(); j++) g.apps.add(p.getString(j));
            }
            out.add(g);
        }
        return out;
    }

    private JSONArray groupsJson() throws JSONException {
        JSONArray a = new JSONArray();
        for (Group g : groups) {
            JSONObject o = new JSONObject();
            o.put("id", g.id);
            o.put("name", g.name);
            if (g.cat != null) o.put("cat", g.cat);
            o.put("custom", g.custom);
            o.put("ordered", g.ordered);
            o.put("apps", new JSONArray(g.apps));
            a.put(o);
        }
        return a;
    }

    /** 백업 파일 내용 */
    String toBackup() throws JSONException {
        JSONObject r = new JSONObject();
        r.put("app", "AppGroup");
        r.put("version", 1);
        r.put("groups", groupsJson());
        r.put("pinned", new JSONArray(pinned));
        r.put("blocked", new JSONArray(blocked));
        r.put("cat", new JSONObject(catCache));
        return r.toString(2);
    }

    /** 백업 파일 불러오기. 형식이 맞지 않으면 false (기존 설정은 그대로) */
    boolean fromBackup(String text) {
        try {
            JSONObject r = new JSONObject(text);
            if (!"AppGroup".equals(r.optString("app"))) return false;
            List<Group> gs = parseGroups(r.getJSONArray("groups"));
            Set<String> pin = new HashSet<>(), blk = new HashSet<>();
            JSONArray a = r.optJSONArray("pinned");
            if (a != null) for (int i = 0; i < a.length(); i++) pin.add(a.getString(i));
            a = r.optJSONArray("blocked");
            if (a != null) for (int i = 0; i < a.length(); i++) blk.add(a.getString(i));
            Map<String, String> cats = new HashMap<>();
            JSONObject c = r.optJSONObject("cat");
            if (c != null) {
                Iterator<String> it = c.keys();
                while (it.hasNext()) {
                    String k = it.next();
                    cats.put(k, c.getString(k));
                }
            }
            groups.clear();
            groups.addAll(gs);
            pinned.clear();
            pinned.addAll(pin);
            blocked.clear();
            blocked.addAll(blk);
            catCache.clear();
            catCache.putAll(cats);
            classified = true;
            save();
            return true;
        } catch (JSONException e) {
            return false;
        }
    }

    private void readSet(String key, Set<String> s) throws JSONException {
        JSONArray a = new JSONArray(sp.getString(key, "[]"));
        for (int i = 0; i < a.length(); i++) s.add(a.getString(i));
    }

    void save() {
        try {
            JSONArray a = groupsJson();
            sp.edit()
                    .putString("groups", a.toString())
                    .putString("pinned", new JSONArray(pinned).toString())
                    .putString("blocked", new JSONArray(blocked).toString())
                    .putString("cat", new JSONObject(catCache).toString())
                    .putBoolean("classified", classified)
                    .apply();
        } catch (JSONException ignored) {
        }
    }

    Group groupOf(String pkg) {
        for (Group g : groups) if (g.apps.contains(pkg)) return g;
        return null;
    }

    /** 해당 카테고리의 그룹을 찾고, 없으면 새로 만든다 */
    Group ensureCat(String cat) {
        for (Group g : groups) if (cat.equals(g.cat)) return g;
        Group g = new Group();
        g.id = UUID.randomUUID().toString();
        g.name = cat;
        g.cat = cat;
        groups.add(g);
        return g;
    }

    Group addCustom(String name) {
        Group g = new Group();
        g.id = UUID.randomUUID().toString();
        g.name = name;
        g.custom = true;
        groups.add(g);
        return g;
    }

    void move(String pkg, Group to) {
        for (Group g : groups) if (g != to) g.apps.remove(pkg);
        if (!to.apps.contains(pkg)) to.apps.add(pkg);  // 이미 있으면 순서 그대로
    }

    /** 비어 있는 자동 그룹 정리 (직접 만든 그룹은 비어도 남김) */
    void cleanup() {
        groups.removeIf(g -> g.apps.isEmpty() && !g.custom);
    }

    /** 앱이 많은 그룹부터, '기타'는 맨 뒤 */
    void sortByCount() {
        Collections.sort(groups, (x, y) -> {
            boolean xo = Categorizer.OTHER.equals(x.cat), yo = Categorizer.OTHER.equals(y.cat);
            if (xo != yo) return xo ? 1 : -1;
            return Integer.compare(y.apps.size(), x.apps.size());
        });
    }
}
