/*
 * Author: Ctrl-Ling
 * Last Modified By: Ctrl-Ling
 * Last Modified At: 2026-12-08 11:10:00 +08:00
 */
package com.mijia.devicesim.bridge;

import android.content.Context;

import com.mijia.devicesim.core.Consts;
import com.mijia.devicesim.core.Log;
import com.mijia.devicesim.core.SimDevice;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/**
 * 模拟设备 → 真设备的主动下发（v458：从 CmdExecutor / VoiceCmdExecutor 里抽出来共用）。
 *
 * <p>为什么要抽这一层：语音（小爱进程命中口令）和脚本（shell / 广播）两条入口，
 * 原来各自实现了一遍「activeRuleFor → fire，失败再按 forwardMap 把编号映射过去硬发」。
 * 两套实现已经开始分叉：语音那边先取 {@code to} 再被 {@code toAction} 覆盖、还漏了
 * extra 为 null 的判断；命令这边按 kind 只取对应字段。合并成一份后，规则只有一套。
 *
 * <p>顺序仍然是固定的两步：
 * <ol>
 *   <li>有主动规则（forwardMap 里带 value/toAction 的精确匹配）就交给 {@link ForwardBridge#fire}；</li>
 *   <li>没有就用 forwardDid + forwardMap 的编号映射直接构造宿主参数下发（整台透传的语义）。</li>
 * </ol>
 * 所有异常吞掉并记日志：转发失败不能影响假设备自己的本地反馈。
 */
public final class ForwardTargets {

    private static final String TAG = "FwdTargets";

    private ForwardTargets() {
    }

    /** 属性写入：先规则、再编号映射，最终调宿主 setPropertyValue。*/
    public static boolean property(Context ctx, SimDevice dev, int siid, int piid, Object value) {
        if (ctx == null || dev == null) return false;
        try {
            ForwardBridge.ActiveRule ar = ForwardBridge.activeRuleFor(
                    dev, siid, piid, ForwardBridge.KIND_PROPERTY, value);
            if (ar != null) return ForwardBridge.fire(ctx, ar);
            String fwdDid = forwardDid(dev);
            if (fwdDid == null) return false;
            int[] to = mapTarget(dev, Consts.propKey(siid, piid), false);
            return to != null && HostApiCaller.setProperty(ctx, fwdDid, to[0], to[1], value);
        } catch (Throwable t) {
            Log.w(TAG + " 属性转发异常: " + t);
            return false;
        }
    }

    /** 动作下发：先规则、再编号映射，最终调宿主 doAction。*/
    public static boolean action(Context ctx, SimDevice dev, int siid, int aiid, Object want) {
        if (ctx == null || dev == null) return false;
        try {
            ForwardBridge.ActiveRule ar = ForwardBridge.activeRuleFor(
                    dev, siid, aiid, ForwardBridge.KIND_ACTION, want);
            if (ar != null) return ForwardBridge.fire(ctx, ar);
            String fwdDid = forwardDid(dev);
            if (fwdDid == null) return false;
            int[] to = mapTarget(dev, Consts.actionKey(siid, aiid), true);
            return to != null && HostApiCaller.doAction(ctx, fwdDid, to[0], to[1], null);
        } catch (Throwable t) {
            Log.w(TAG + " 动作转发异常: " + t);
            return false;
        }
    }

    /** 配置里的目标真设备 did；未配置/空白返回 null。*/
    public static String forwardDid(SimDevice dev) {
        if (dev == null || dev.extra == null) return null;
        String did = dev.extra.get(ForwardBridge.K_FORWARD_DID);
        if (did == null) return null;
        did = did.trim();
        return did.isEmpty() ? null : did;
    }

    /**
     * forwardMap 里 {@code from} 精确匹配那一项的 to。
     * 动作优先 {@code toAction}，其次 {@code to}；属性只看 {@code to}。
     * 没有匹配项时返回原编号（整台透传：两边编号一致）。
     */
    public static int[] mapTarget(SimDevice dev, String fromKey, boolean preferAction) {
        String toKey = fromKey;
        String raw = dev == null || dev.extra == null ? null : dev.extra.get(ForwardBridge.K_FORWARD_MAP);
        if (raw != null && !raw.trim().isEmpty()) {
            try {
                JSONArray arr = new JSONArray(raw);
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject o = arr.optJSONObject(i);
                    if (o == null || !fromKey.equals(o.optString("from", "").trim())) continue;
                    String act = o.optString("toAction", "").trim();
                    String to = o.optString("to", "").trim();
                    if (preferAction && !act.isEmpty()) toKey = act;
                    else if (!to.isEmpty()) toKey = to;
                    break;
                }
            } catch (Throwable t) {
                Log.v(TAG + " forwardMap 解析失败: " + t);
            }
        }
        return parseKey(toKey);
    }

    /** 命令里的 args：[{"name":"controller","value":1}] → 宿主 SpecParam 列表。*/
    public static List<HostApiCaller.Arg> parseArgs(JSONArray ja) {
        if (ja == null) return null;
        List<HostApiCaller.Arg> out = new ArrayList<>();
        for (int i = 0; i < ja.length(); i++) {
            JSONObject o = ja.optJSONObject(i);
            if (o == null) continue;
            String name = o.optString("name", "").trim();
            if (name.isEmpty()) continue;
            out.add(new HostApiCaller.Arg(name, o.opt("value")));
        }
        return out;
    }

    /** "siid:piid" / "siid:aiid" → int[2]；格式不对返回 null。*/
    public static int[] parseKey(String key) {
        if (key == null) return null;
        String[] p = key.split(":");
        if (p.length != 2) return null;
        try {
            return new int[]{Integer.parseInt(p[0].trim()), Integer.parseInt(p[1].trim())};
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
