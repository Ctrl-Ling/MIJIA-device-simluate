/*
 * Author: Ctrl-Ling
 * Last Modified By: Ctrl-Ling
 * Last Modified At: 2026-12-07 16:40:00 +08:00
 */
package com.mijia.devicesim.core;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.text.Collator;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 设备列表的底层顺序：<b>先按家庭分，再按房间分</b>，最后才看原有先后。
 *
 * <p>为什么要有这条规则：配置里的 {@code sort} 原来只是「谁先加进来的」，跨家庭、跨房间
 * 全凭加入时间穿插。设备一多（尤其多套房各十几个房间），清单和米家首页都是一锅乱炖，
 * 改完某台设备的房间它也不会挪位置——看不出这堆东西到底属于哪套房。
 *
 * <p>顺序从哪来：{@code homes.json} 是米家自己推过来的家庭+房间清单，
 * 里面的数组顺序就是用户在米家看到的顺序（家庭顺序、房间顺序）。这里直接借用，
 * 不自己发明拼音序——用户改了米家里的房间顺序，模块清单跟着变才符合直觉。
 * 读不到 homes.json（从没开过米家）时退化成「未登记家庭按 id、房间按名称」，
 * 至少保证同一家庭/同一房间的设备是连续的。
 *
 * <p>只重排「家庭+房间」这一层：同组内保持原有先后，用户拖过的顺序不会被抹掉。
 */
public final class DeviceOrder {

    /** 分组键分隔符：家庭 id 和房间名都可能含常规字符，用不可见字符隔开。*/
    public static final char SEP = '\u0000';

    /** 排序依据：家庭顺序 / 房间顺序 / 家庭显示名，全部来自 homes.json。*/
    public static final class Layout {
        /** 未登记（不在 homes.json 里）的家庭/房间，排在已登记的后面。*/
        static final int UNKNOWN = Integer.MAX_VALUE;

        final List<String> homeIds = new ArrayList<String>();
        final Map<String, String> homeNames = new HashMap<String, String>();
        /** homeId + SEP + 房间名 → 房间在该家庭里的位置。*/
        final Map<String, Integer> roomRank = new HashMap<String, Integer>();

        public Layout() {
        }

        /** 登记一个家庭（顺序即调用顺序，和 homes.json 的数组顺序一致）。*/
        public Layout addHome(String homeId, String homeName) {
            String id = homeId == null ? "" : homeId.trim();
            if (id.isEmpty() || homeNames.containsKey(id)) return this;
            homeIds.add(id);
            homeNames.put(id, homeName == null ? "" : homeName.trim());
            return this;
        }

        /** 登记某家庭下的一个房间（顺序即米家里的房间顺序）。*/
        public Layout addRoom(String homeId, String roomName) {
            String id = homeId == null ? "" : homeId.trim();
            String key = id + SEP + Consts.effectiveRoom(roomName);
            if (id.isEmpty() || roomRank.containsKey(key)) return this;
            int next = 0;
            String prefix = id + SEP;
            for (String k : roomRank.keySet()) if (k.startsWith(prefix)) next++;
            roomRank.put(key, next);
            return this;
        }

        public boolean isEmpty() {
            return homeIds.isEmpty();
        }

        public int homeRank(String homeId) {
            String id = homeId == null ? "" : homeId.trim();
            if (id.isEmpty()) return UNKNOWN;      // 留空 = 所有家庭，单独归到最后一组
            int i = homeIds.indexOf(id);
            return i < 0 ? UNKNOWN : i;
        }

        /** 家庭显示名；没登记的家庭用「家庭 <id>」兜底，和 HomeScope 里的写法一致。*/
        public String homeName(String homeId) {
            String id = homeId == null ? "" : homeId.trim();
            if (id.isEmpty()) return "所有家庭";
            String n = homeNames.get(id);
            return n == null || n.trim().isEmpty() ? ("家庭 " + id) : n;
        }

        public int roomRank(String homeId, String room) {
            String id = homeId == null ? "" : homeId.trim();
            Integer r = roomRank.get(id + SEP + Consts.effectiveRoom(room));
            return r == null ? UNKNOWN : r;
        }
    }

    private DeviceOrder() {
    }

    /** 从 homes.json 读排序依据；读不到也不报错，返回空 Layout（退化成按 id/名称排）。*/
    public static Layout readLayout(Context ctx) {
        Layout out = new Layout();
        if (ctx == null) return out;
        String raw;
        try {
            raw = ConfigChannel.readHomes(ctx);
        } catch (Throwable t) {
            return out;
        }
        if (raw == null || raw.trim().isEmpty()) return out;
        try {
            JSONArray homes = new JSONArray(raw);
            for (int i = 0; i < homes.length(); i++) {
                JSONObject h = homes.optJSONObject(i);
                if (h == null) continue;
                String id = h.optString("id", "").trim();
                if (id.isEmpty()) continue;
                out.addHome(id, h.optString("name", ""));
                JSONArray rooms = h.optJSONArray("rooms");
                if (rooms == null) continue;
                for (int j = 0; j < rooms.length(); j++) {
                    JSONObject r = rooms.optJSONObject(j);
                    if (r == null) continue;
                    out.addRoom(id, r.optString("name", ""));
                }
            }
        } catch (Throwable ignored) {
            // 半截/老格式的 homes.json：能解析多少算多少，解析不了就当没有
        }
        return out;
    }

    /**
     * 这个列表现在的顺序是否已经满足「家庭 → 房间」。
     * 用来判断要不要重排：已经合规就一个字都不动，避免每次进界面都写一次配置。
     */
    public static boolean isGrouped(List<SimDevice> devices, Layout layout) {
        if (devices == null || devices.size() < 2) return true;
        Comparator<SimDevice> cmp = comparator(layout);
        for (int i = 1; i < devices.size(); i++) {
            if (cmp.compare(devices.get(i - 1), devices.get(i)) > 0) return false;
        }
        return true;
    }

    /**
     * 就地把列表重排成「家庭 → 房间 → 原有先后」，并让 {@code sort} 跟着走。
     * 已经合规时返回 false，不做任何写入。
     */
    public static boolean regroup(List<SimDevice> devices, Layout layout) {
        if (devices == null || devices.size() < 2) return false;
        if (isGrouped(devices, layout)) return false;
        Collections.sort(devices, comparator(layout));
        resequence(devices);
        return true;
    }

    /**
     * v563：把置顶的设备提到最前（相对顺序不变），其余按原样跟随。
     *
     * <p>「置顶 = 不管怎么排都别把它埋了」，所以每一条会改动顺序的路径（按名称/时间排序、
     * 取消排序还原、详情页切置顶）都要先过一遍这里。没置顶的设备一台不动。</p>
     */
    public static List<SimDevice> liftPinned(List<SimDevice> src) {
        if (src == null) return new ArrayList<SimDevice>();
        boolean has = false;
        for (SimDevice d : src) {
            if (d != null && d.pinned) {
                has = true;
                break;
            }
        }
        if (!has) return src;
        List<SimDevice> out = new ArrayList<SimDevice>(src.size());
        for (SimDevice d : src) if (d != null && d.pinned) out.add(d);
        for (SimDevice d : src) if (d == null || !d.pinned) out.add(d);
        return out;
    }

    /** sort 从 1 开始按当前顺序重排：注入顺序 = 界面顺序，看得见的就是生效的。*/
    public static void resequence(List<SimDevice> devices) {
        if (devices == null) return;
        for (int i = 0; i < devices.size(); i++) devices.get(i).sort = i + 1;
    }

    /**
     * 先家庭、再房间、最后保持原序（Collections.sort 是稳定排序，同组不会被打乱）。
     * 未登记的家庭/房间排已知的后面：它们的顺序本来就没有权威来源，别抢占已登记的位置。
     */
    public static Comparator<SimDevice> comparator(final Layout layout) {
        return comparator(layout, true);
    }

    /**
     * v568：可按需忽略置顶。
     *
     * <p>首页房间视图拿这个 comparator 排序，<b>顺带决定分组先后</b>。置顶设备若无条件排最前，
     * 它所在的那个房间会整组提前到别的房间前面，组内也会被打乱 —— 和房间视图「跟米家一致、
     * 组内保持底层顺序」的说法直接冲突。所以房间视图传 {@code pinnedFirst = false}：
     * 置顶只影响设备视图的顺序。</p>
     */
    public static Comparator<SimDevice> comparator(final Layout layout, final boolean pinnedFirst) {
        final Layout l = layout == null ? new Layout() : layout;
        final Collator coll = Collator.getInstance(Locale.CHINA);
        coll.setStrength(Collator.PRIMARY);
        return new Comparator<SimDevice>() {
            @Override
            public int compare(SimDevice a, SimDevice b) {
                if (a == b) return 0;
                // v562：置顶的设备在设备视图里排最前，否则「置顶」换个排序就失效
                // v568：房间视图传 pinnedFirst = false，理由见上面那个重载的注释
                if (pinnedFirst && a.pinned != b.pinned) return a.pinned ? -1 : 1;
                int ha = l.homeRank(a.homeId);
                int hb = l.homeRank(b.homeId);
                if (ha != hb) return ha < hb ? -1 : 1;
                if (ha == Layout.UNKNOWN) {
                    // 都没登记（或都是「所有家庭」）：按 id 聚拢，保证同一家庭的设备挨在一起
                    int c = nz(a.homeId).compareTo(nz(b.homeId));
                    if (c != 0) return c < 0 ? -1 : 1;
                }
                String ra = Consts.effectiveRoom(a.roomName);
                String rb = Consts.effectiveRoom(b.roomName);
                int qa = l.roomRank(a.homeId, ra);
                int qb = l.roomRank(b.homeId, rb);
                if (qa != qb) return qa < qb ? -1 : 1;
                if (qa == Layout.UNKNOWN) {
                    int c = coll.compare(ra, rb);
                    if (c != 0) return c < 0 ? -1 : 1;
                }
                return 0;
            }
        };
    }

    /** 家庭 + 房间 的分组键（房间视图用它分组，两个家庭的同名房间不会并成一组）。*/
    public static String groupKey(SimDevice d) {
        return nz(d.homeId) + SEP + Consts.effectiveRoom(d.roomName);
    }

    /** 组头显示名：多家庭时带家庭名，单家庭时保持原样（不啰嗦）。*/
    public static String groupTitle(Layout layout, String homeId, String room, boolean withHome) {
        String r = Consts.effectiveRoom(room);
        if (!withHome) return r;
        Layout l = layout == null ? new Layout() : layout;
        return l.homeName(homeId) + " · " + r;
    }

    /** 家庭 + 房间 快照，用来判断「设备归属被改过没有」：只有归属变了才需要重排。*/
    public static Map<String, String> membershipOf(List<SimDevice> devices) {
        Map<String, String> out = new LinkedHashMap<String, String>();
        if (devices == null) return out;
        for (SimDevice d : devices) out.put(d.did, groupKey(d));
        return out;
    }

    private static String nz(String v) {
        return v == null ? "" : v.trim();
    }
}
