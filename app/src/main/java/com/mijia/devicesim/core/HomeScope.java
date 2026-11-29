/*
 * Author: WorkBuddy
 * Last Modified At: 2026-11-28 18:45:00 +08:00
 */
package com.mijia.devicesim.core;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 「家庭维度」的公共判定，跑在米家进程里被各注入 Hook 共用。
 *
 * <p>解决三件事：
 * <ol>
 *   <li>设备的 {@code homeId} 归属判定：留空 = 所有家庭（兼容老配置），填了就只进那一个家庭；</li>
 *   <li>运行时的 roomId → homeId 反查表：Home#getRoomList() 时建立，
 *       让只拿到 Room / roomId 的 Hook 也能按家庭过滤；</li>
 *   <li>把米家真实家庭+房间清单汇总成 homes.json 推给模块界面，供「所属家庭 / 所属房间」选择。</li>
 * </ol>
 *
 * <p>纯 Java + org.json，Hook 进程和界面进程都能加载；任何一步失败都吞掉，绝不把米家带崩。
 */
public final class HomeScope {

    private HomeScope() {
    }

    /** roomId → homeId，Home#getRoomList() 时填充。*/
    private static final Map<String, String> sRoomHome = new ConcurrentHashMap<>();

    /** homeId → 家庭信息（名字 + 房间列表），跨多次 getRoomList 累积。*/
    private static final Map<String, JSONObject> sHomes = new LinkedHashMap<>();
    private static volatile String sHomesJson;

    public static void rememberRoom(String roomId, String homeId) {
        if (roomId == null || roomId.isEmpty() || homeId == null || homeId.isEmpty()) return;
        sRoomHome.put(roomId, homeId);
    }

    public static String homeIdOfRoom(Object room, String idFieldValue) {
        if (room != null) {
            try {
                String v = XposedBridgeFieldReader.readString(room, "homeId");
                if (v != null && !v.isEmpty()) return v;
            } catch (Throwable ignored) {
            }
        }
        return idFieldValue == null ? null : sRoomHome.get(idFieldValue);
    }

    public static String homeIdOfRoomId(String roomId) {
        return roomId == null ? null : sRoomHome.get(roomId);
    }

    /**
     * 设备是否属于当前这个家庭。
     * <ul>
     *   <li>设备 homeId 留空 → 所有家庭都进（老配置行为，避免升级后设备凭空消失）；</li>
     *   <li>当前家庭 id 读不到 → 不筛（宁可多显示，不可少显示）；</li>
     *   <li>两边都有值 → 必须相等。</li>
     * </ul>
     */
    public static boolean deviceMatchesHome(SimDevice d, String currentHomeId) {
        if (d == null) return false;
        String want = d.homeId == null ? "" : d.homeId.trim();
        if (want.isEmpty()) return true;
        if (currentHomeId == null || currentHomeId.trim().isEmpty()) return true;
        return want.equals(currentHomeId.trim());
    }

    /** 记录一个家庭（名字 + 房间），并在内容变化时推 homes.json 给模块界面。*/
    public static void captureHome(Context ctx, String homeId, String homeName, JSONArray rooms) {
        if (homeId == null || homeId.trim().isEmpty()) return;
        try {
            JSONObject entry = new JSONObject();
            entry.put("id", homeId);
            entry.put("name", homeName == null || homeName.trim().isEmpty() ? ("家庭 " + homeId) : homeName.trim());
            entry.put("rooms", rooms == null ? new JSONArray() : rooms);
            sHomes.put(homeId, entry);

            if (rooms != null) {
                for (int i = 0; i < rooms.length(); i++) {
                    JSONObject r = rooms.optJSONObject(i);
                    if (r == null) continue;
                    rememberRoom(r.optString("id"), homeId);
                }
            }
            publish(ctx);
        } catch (Throwable t) {
            Log.v("HomeScope 家庭记录跳过: " + t);
        }
    }

    /** 汇总已见过的所有家庭写进 homes.json；内容没变就不写，避免刷屏。*/
    public static void publish(Context ctx) {
        if (ctx == null) return;
        try {
            JSONArray arr = new JSONArray();
            for (JSONObject o : sHomes.values()) arr.put(o);
            String json = arr.toString();
            if (json.equals(sHomesJson)) return;
            if (ConfigChannel.writeHomes(ctx, json)) sHomesJson = json;
        } catch (Throwable t) {
            Log.v("HomeScope homes.json 推送失败: " + t);
        }
    }

    /**
     * 极小的反射读字符串工具：不想让 HomeScope 依赖 xposed 的 XposedHelpers
     * （界面进程也加载这个类，那边没有 Xposed 运行时）。
     */
    private static final class XposedBridgeFieldReader {
        static String readString(Object target, String name) {
            if (target == null) return null;
            Class<?> c = target.getClass();
            while (c != null && c != Object.class) {
                try {
                    java.lang.reflect.Field f = c.getDeclaredField(name);
                    f.setAccessible(true);
                    Object v = f.get(target);
                    if (v == null) return null;
                    String s = String.valueOf(v);
                    return s.isEmpty() ? null : s;
                } catch (NoSuchFieldException e) {
                    c = c.getSuperclass();
                } catch (Throwable t) {
                    return null;
                }
            }
            return null;
        }
    }
}
