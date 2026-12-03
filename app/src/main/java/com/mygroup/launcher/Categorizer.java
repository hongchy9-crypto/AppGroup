package com.mygroup.launcher;

import android.content.pm.ApplicationInfo;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** 앱을 구글 플레이스토어 카테고리로 분류 */
public class Categorizer {

    static final String OTHER = "기타";

    /** 플레이스토어 카테고리 코드 → 한글 이름 */
    private static final Map<String, String> PLAY = new HashMap<>();
    /** 플레이스토어에 없거나 확인이 안 될 때 쓰는 기본값 */
    private static final Map<String, String> KNOWN = new HashMap<>();

    private static final Pattern CATEGORY =
            Pattern.compile("\"applicationCategory\"\\s*:\\s*\"([A-Z_]+)\"");

    static {
        String[][] p = {
                {"ART_AND_DESIGN", "예술/디자인"}, {"AUTO_AND_VEHICLES", "자동차"},
                {"BEAUTY", "뷰티"}, {"BOOKS_AND_REFERENCE", "도서/참고자료"},
                {"BUSINESS", "비즈니스"}, {"COMICS", "만화"},
                {"COMMUNICATION", "커뮤니케이션"}, {"DATING", "데이트"},
                {"EDUCATION", "교육"}, {"ENTERTAINMENT", "엔터테인먼트"},
                {"EVENTS", "이벤트"}, {"FINANCE", "금융"},
                {"FOOD_AND_DRINK", "식음료"}, {"HEALTH_AND_FITNESS", "건강/운동"},
                {"HOUSE_AND_HOME", "부동산/홈 인테리어"}, {"LIBRARIES_AND_DEMO", "라이브러리/데모"},
                {"LIFESTYLE", "라이프스타일"}, {"MAPS_AND_NAVIGATION", "지도/내비게이션"},
                {"MEDICAL", "의료"}, {"MUSIC_AND_AUDIO", "음악/오디오"},
                {"NEWS_AND_MAGAZINES", "뉴스/잡지"}, {"PARENTING", "육아"},
                {"PERSONALIZATION", "맞춤 설정"}, {"PHOTOGRAPHY", "사진"},
                {"PRODUCTIVITY", "생산성"}, {"SHOPPING", "쇼핑"},
                {"SOCIAL", "소셜"}, {"SPORTS", "스포츠"},
                {"TOOLS", "도구"}, {"TRAVEL_AND_LOCAL", "여행/지역정보"},
                {"VIDEO_PLAYERS", "동영상 플레이어/편집기"}, {"WEATHER", "날씨"},
        };
        for (String[] x : p) PLAY.put(x[0], x[1]);

        String[][] k = {
                // 삼성·안드로이드 기본 앱 (플레이스토어에 없음)
                {"com.sec.android.gallery3d", "사진"}, {"com.sec.android.app.camera", "사진"},
                {"com.samsung.android.app.notes", "생산성"}, {"com.samsung.android.calendar", "생산성"},
                {"com.sec.android.app.sbrowser", "커뮤니케이션"}, {"com.samsung.android.dialer", "커뮤니케이션"},
                {"com.samsung.android.messaging", "커뮤니케이션"}, {"com.android.vending", "도구"},
                // 자주 쓰는 앱 (인터넷이 안 될 때 대비)
                {"com.android.chrome", "커뮤니케이션"}, {"com.kakao.talk", "커뮤니케이션"},
                {"org.telegram.messenger", "커뮤니케이션"}, {"com.whatsapp", "커뮤니케이션"},
                {"com.microsoft.office.outlook", "생산성"}, {"com.google.android.gm", "커뮤니케이션"},
                {"com.korail.talk", "여행/지역정보"}, {"com.kebhana.hanapush", "금융"},
                {"com.google.android.youtube", "동영상 플레이어/편집기"}, {"com.iloen.melon", "음악/오디오"},
                {"com.facebook.katana", "소셜"}, {"com.instagram.android", "소셜"},
                {"com.pinterest", "라이프스타일"}, {"com.zhiliaoapp.musically", "엔터테인먼트"},
                {"com.nhn.android.nmap", "지도/내비게이션"}, {"com.google.android.apps.maps", "여행/지역정보"},
                {"com.skt.tmap.ku", "지도/내비게이션"}, {"com.kakao.taxi", "지도/내비게이션"},
                {"com.coupang.mobile", "쇼핑"}, {"com.ebay.kr.gmarket", "쇼핑"},
                {"com.ebay.kr.auction", "쇼핑"}, {"com.openai.chatgpt", "생산성"},
                {"com.Slack", "비즈니스"},
        };
        for (String[] x : k) KNOWN.put(x[0], x[1]);
    }

    /** 플레이스토어에 없는 기본 앱인지 (확인 생략) */
    static boolean isSystem(String pkg) {
        return pkg.startsWith("com.sec.")
                || pkg.startsWith("com.samsung.")
                || (pkg.startsWith("com.android.") && !pkg.equals("com.android.chrome"));
    }

    /** 인터넷 없이 추측 */
    static String local(String pkg, ApplicationInfo ai) {
        String v = KNOWN.get(pkg);
        if (v != null) return v;
        if (isSystem(pkg)) return "도구";
        if (ai != null) {
            switch (ai.category) {
                case ApplicationInfo.CATEGORY_GAME: return "게임";
                case ApplicationInfo.CATEGORY_AUDIO: return "음악/오디오";
                case ApplicationInfo.CATEGORY_VIDEO: return "동영상 플레이어/편집기";
                case ApplicationInfo.CATEGORY_IMAGE: return "사진";
                case ApplicationInfo.CATEGORY_SOCIAL: return "소셜";
                case ApplicationInfo.CATEGORY_NEWS: return "뉴스/잡지";
                case ApplicationInfo.CATEGORY_MAPS: return "지도/내비게이션";
                case ApplicationInfo.CATEGORY_PRODUCTIVITY: return "생산성";
                default: break;
            }
        }
        String l = pkg.toLowerCase(Locale.ROOT);
        String[] fin = {"bank", "card", "pay", "stock", "invest", "securities", "insurance", "finance", "toss"};
        for (String w : fin) if (l.contains(w)) return "금융";
        String[] shop = {"shop", "mall", "coupang", "gmarket", "auction", "musinsa"};
        for (String w : shop) if (l.contains(w)) return "쇼핑";
        return OTHER;
    }

    /**
     * 플레이스토어 페이지에서 카테고리를 읽어온다.
     * 결과: 카테고리 이름 / 스토어에 없으면 "" / 인터넷 오류면 null
     */
    static String fetch(String pkg) {
        HttpURLConnection c = null;
        try {
            URL u = new URL("https://play.google.com/store/apps/details?id="
                    + URLEncoder.encode(pkg, "UTF-8") + "&hl=ko&gl=KR");
            c = (HttpURLConnection) u.openConnection();
            c.setConnectTimeout(8000);
            c.setReadTimeout(12000);
            c.setRequestProperty("User-Agent",
                    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Safari/537.36");
            c.setRequestProperty("Accept-Language", "ko-KR,ko;q=0.9");
            int code = c.getResponseCode();
            if (code == 404) return "";
            if (code != 200) return null;
            StringBuilder sb = new StringBuilder();
            try (BufferedReader r = new BufferedReader(new InputStreamReader(c.getInputStream(), "UTF-8"))) {
                char[] buf = new char[16384];
                int n;
                while ((n = r.read(buf)) > 0) sb.append(buf, 0, n);
            }
            Matcher m = CATEGORY.matcher(sb);
            if (m.find()) {
                String codeName = m.group(1);
                if (codeName.startsWith("GAME")) return "게임";
                String v = PLAY.get(codeName);
                return v == null ? "" : v;
            }
            return "";
        } catch (Exception e) {
            return null;
        } finally {
            if (c != null) c.disconnect();
        }
    }
}
