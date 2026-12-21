/*
 * Author: WorkBuddy
 * Last Modified At: 2026-12-12
 */
package com.mijia.devicesim.ui;

import android.app.Activity;

import com.mijia.devicesim.R;
import com.mijia.devicesim.core.ConfigChannel;
import com.mijia.devicesim.core.Toasts;
import com.mijia.devicesim.core.HaOverview;
import com.mijia.devicesim.core.DeviceClone;
import com.mijia.devicesim.core.DeviceOrder;
import com.mijia.devicesim.core.SimConfig;
import com.mijia.devicesim.core.SimDevice;
import com.mijia.devicesim.voice.VoiceRuleStore;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * v557：设备级动作的唯一实现。
 *
 * <p>以前「删除」在首页长按和详情页各写一套：首页会清状态机、语音口令并进撤销栈，
 * 详情页只把设备从配置里 remove 掉，删完还会留下指向旧 did 的语音转发和状态文件；
 * 「克隆」也分成首页 1–20 台、可选中是否加实体后缀，详情页只克隆 1 台且强制加后缀。
 * 同一个动作在两处结果不同，用户很难预期。</p>
 *
 * <p>这里只收口「配置 + 状态机 + 语音」三件事；撤销栈仍然留在 {@link MainActivity}，
 * 因为它是界面会话状态。详情页删除后把 {@link DeleteReceipt} 通过 Activity result 带回首页，
 * 首页用同一套 {@code BatchUndo} 接上，这样详情页删除也能撤销。</p>
 */
public final class DeviceActions {

    private DeviceActions() {
    }

    /** 删除回执：撤销需要设备原对象、原位置和删除前的语音表。 */
    public static final class DeleteReceipt {
        public final SimDevice device;
        public final int index;
        public final String voiceSnapshot;
        public final boolean voiceRemoved;

        DeleteReceipt(SimDevice device, int index, String voiceSnapshot, boolean voiceRemoved) {
            this.device = device;
            this.index = index;
            this.voiceSnapshot = voiceSnapshot;
            this.voiceRemoved = voiceRemoved;
        }
    }

    /**
     * 删除一台设备：先从配置移除并落库，落库成功后才清状态机和语音。
     *
     * <p>顺序很重要：如果先清状态/语音再发现配置写不进去，用户会看到「设备还在但状态没了」。
     * 先写配置，失败就把设备插回原位置，状态机和语音保持原样。</p>
     *
     * @return 成功返回回执；配置写不进去返回 null
     */
    /**
     * v566：删除确认的统一口径 —— 首页行菜单 / 批量栏 / 详情页「更多」共用这一份。
     *
     * <p>以前两处各写一段：首页说「云端解绑、关联自动化失效」，详情页只说「移除、清本地状态」。
     * 同一个删除按钮给出两种后果，用户在详情页删完才发现自动化挂了。</p>
     */
    public static String deleteConfirmText(Activity act, SimDevice d) {
        if (act == null || d == null) return "";
        String did = d.did == null || d.did.trim().isEmpty() ? "/" : d.did;
        return act.getString(R.string.confirm_delete_title) + "\n"
                + d.name + " / " + did + "\n\n"
                + act.getString(R.string.confirm_delete_body);
    }

    /**
     * v567：重置一台设备的实时状态，首页行菜单和详情页「更多」共用。
     *
     * <p>以前两页各自调 {@code StateBridge.resetDevice}，失败还说两套原因：首页「钩子没连上
     * （米家是否在运行、模块作用域是否勾选）」，详情页「读不到本地状态」。底层只有一种失败，
     * 说清楚一次就够。</p>
     *
     * @return 失败时返回给用户看的原因；成功返回 {@code null}
     */
    public static String resetState(Activity act, SimDevice d) {
        if (act == null || d == null) return act == null ? null : act.getString(R.string.msg_reset_failed);
        if (d.did == null || d.did.trim().isEmpty()) return act.getString(R.string.msg_reset_failed);
        try {
            return StateBridge.resetDevice(act, d.did) ? null : act.getString(R.string.msg_reset_failed);
        } catch (Throwable t) {
            return act.getString(R.string.msg_reset_failed);
        }
    }

    /**
     * v567：批量删除共用同一份后果说明。
     *
     * <p>以前批量删除写的是「删掉的只是模块里的模拟设备配置，米家那边重启后会跟着消失」，
     * 单台删除写的是「云端解绑、关联自动化会失效」——同一件事两种后果，用户批量删完
     * 才发现自动化挂了。现在后果段完全复用 {@link R.string#confirm_delete_body}。</p>
     */
    public static String deleteConfirmText(Activity act, int count, String names) {
        if (act == null) return "";
        return act.getString(R.string.confirm_delete_batch_title, count) + "\n"
                + (names == null ? "" : names) + "\n\n"
                + act.getString(R.string.confirm_delete_body);
    }

    public static DeleteReceipt delete(Activity act, SimConfig cfg, SimDevice d) {
        return delete(act, cfg, d, null);
    }

    /**
     * v685：单台删除，口径与 {@link #deleteMany} 一致。
     *
     * <p>返回 null 只表示「写盘失败」；「这台本来就不在配置里」由 {@code nothing[0]} 报出来
     * —— 那不是失败，界面不该说「删除失败」，更不该让用户下拉刷新再删一次（它已经没有了）。</p>
     */
    public static DeleteReceipt delete(Activity act, SimConfig cfg, SimDevice d, boolean[] nothing) {
        List<DeleteReceipt> one = deleteMany(act, cfg,
                java.util.Collections.singletonList(d));
        if (one != null && one.isEmpty() && nothing != null && nothing.length > 0) nothing[0] = true;
        return one == null || one.isEmpty() ? null : one.get(0);
    }

    /**
     * v685「要删的是哪几台」的裁决结果。
     *
     * <p>{@link #gone} 里拿的是**当前配置里的实例**（不是调用方手里的旧行），下标与它一一对应；
     * {@link #absent} 单独数「想在清单里找、确实找不到」的台数 —— 有了它，「一台都没得删」
     * 才能跟「写盘失败」分开报，而不是一起掉进「删除失败：配置通道不可用」。</p>
     */
    static final class Targets {
        final List<SimDevice> gone = new ArrayList<SimDevice>();
        final List<Integer> at = new ArrayList<Integer>();
        /** 确实不在清单里的台数（同一个 did 重复传入只算一台）。*/
        int absent;

        boolean none() {
            return gone.isEmpty();
        }
    }

    /**
     * v685：把「要删的是哪几台」收成一次裁决。
     *
     * <p>以前这段内联在 {@link #deleteMany} 里，三个坑：① 同一个 did 传两遍会往 {@code at}
     * 里塞两个相同下标，「从后往前删」时第二个 {@code remove} 删掉的是**旁边那台**；
     * ② did 是空白时仍走兜底匹配 —— 空串能跟配置里另一台空 did 相等，删的是别人；
     * ③ 找不到的台数与「找到了」混在一起，出口只剩一个 null。三条都有单测。</p>
     */
    static Targets resolve(SimConfig cfg, List<SimDevice> wanted) {
        Targets out = new Targets();
        if (cfg == null || cfg.devices == null || wanted == null || wanted.isEmpty()) return out;
        Set<Integer> seen = new HashSet<Integer>();
        Set<String> absent = new HashSet<String>();
        for (SimDevice d : wanted) {
            if (d == null) continue;
            int i = cfg.devices.indexOf(d);
            // v678：SimDevice 没有 equals，indexOf 是「同一个对象」才算命中。
            // 自检修复/重载之后配置对象会被整份替换，列表行里攥着的还是旧实例，
            // 于是这里一个都找不到、直接返回 null —— 界面却报「配置通道不可用」，
            // 一次写盘都没发生。按 did 再找一遍，删的必须是当前清单里的那一台。
            // v685：did 空白时不做这一步 —— 空串能跟另一台空 did 相等，删的就是别人了。
            String did = d.did == null ? "" : d.did.trim();
            if (i < 0 && !did.isEmpty()) {
                for (int k = 0; k < cfg.devices.size(); k++) {
                    SimDevice x = cfg.devices.get(k);
                    if (x != null && x.did != null && x.did.equals(d.did)) {
                        i = k;
                        break;
                    }
                }
            }
            if (i < 0) {
                absent.add(did);
                continue;
            }
            // 同一台只算一次：重复的入参不许变成两次 remove
            if (!seen.add(i)) continue;
            out.gone.add(cfg.devices.get(i));
            out.at.add(i);
        }
        out.absent = absent.size();
        return out;
    }

    /**
     * v685：「这几台本来就不在清单里了」的真相说明。
     *
     * <p>不是失败，也不要求用户再来一次 —— 以前这里写「（列表数据过期），下拉刷新后再删」，
     * 刷新之后同样没有可删的对象，等于让用户白走一步（教训 3）。</p>
     */
    public static String alreadyGoneNote(int asked, int nowCount) {
        return "这 " + Math.max(0, asked) + " 台已经不在清单里了（现在共 "
                + Math.max(0, nowCount) + " 台），不用再删";
    }

    /**
     * v686：写盘失败时把删掉的设备插回原位置。
     *
     * <p>「按原位插回」以前是按入参顺序逐个 {@code add} 的，而 {@code at} 的顺序就是入参顺序：
     * 批量删除的入参来自 {@code selectedDevices()}（按清单顺序，天然升序），可米家侧墓碑同步
     * （{@code syncDeleteRemoved}）的入参是 {@code removed} 数组的顺序，也就是用户在米家里
     * 删除的先后 —— 可以从下往上。下标乱序时逐个插回会插错位置：
     * 清单 A/B/C/D，要删 C、B（下标 [2,1]），回滚得到 A/B/D/C。</p>
     *
     * <p>错位之后再被 {@link DeviceOrder#resequence} 按位置重编 {@code sort}，
     * 一次「删除失败」就顺手打乱了用户自己拖出来的顺序。正确做法是按下标升序插回：
     * 删除是从后往前做的，还原就必须从前往后做，才能逐位对上。</p>
     */
    static void restore(SimConfig cfg, List<SimDevice> gone, List<Integer> at) {
        if (cfg == null || cfg.devices == null || gone == null || at == null) return;
        int n = Math.min(gone.size(), at.size());
        if (n <= 0) return;
        // 按下标升序排一遍（相同下标保持原顺序）；一次删除不过几十台，插入排序足够
        int[] order = new int[n];
        for (int i = 0; i < n; i++) order[i] = i;
        for (int i = 1; i < n; i++) {
            int cur = order[i];
            int j = i - 1;
            while (j >= 0 && at.get(order[j]) > at.get(cur)) {
                order[j + 1] = order[j];
                j--;
            }
            order[j + 1] = cur;
        }
        for (int k = 0; k < n; k++) {
            int src = order[k];
            SimDevice d = gone.get(src);
            if (d == null) continue;
            int back = at.get(src);
            if (back < 0) back = 0;
            if (back > cfg.devices.size()) back = cfg.devices.size();
            cfg.devices.add(back, d);
        }
    }

    /**
     * v558：删除多台（首页批量删除、同步删除米家侧已删、单台删除都走这里）。
     *
     * <p>之前同一套「从配置移除 → 复位状态机 → 清语音口令 → 落库」写了三份，
     * 批量删除那份还是内联在 MainActivity 里，改一处忘一处就会出现「批量删完留下死口令」
     * 这种只有批量才有的问题。统一到这里之后，落库只有一次，撤销用的原位置由回执带回去。</p>
     *
     * @return 成功返回每台的回执（顺序与入参一致）；一台都没得删返回**空列表**；
     *         配置写不进去返回 null（已回滚）
     */
    public static List<DeleteReceipt> deleteMany(Activity act, SimConfig cfg, List<SimDevice> devices) {
        if (act == null || cfg == null || devices == null || devices.isEmpty()) return null;
        final Targets t = resolve(cfg, devices);
        if (t.none()) {
            // v685：一台都没找到 ≠ 写盘失败。以前这里 noteUiFailure + 返回 null，
            // 界面报「删除失败：这几台已经不在当前清单里了（列表数据过期），下拉刷新后再删」——
            // 可它们本来就不在清单里，刷新之后再删一次还是同一个结果（教训 3）。
            // 现在回空列表：null = 写盘失败，空 = 没有可删的，界面按真相把列表刷一遍就行。
            return new ArrayList<DeleteReceipt>();
        }
        // 撤销要连语音表一起还原，所以在动手之前先留一份原样
        String voice = VoiceRuleStore.rawSnapshot(act);
        final List<SimDevice> gone = t.gone;
        final List<Integer> at = t.at;
        // 从后往前删，前面记录的下标才不会因为删除而位移
        List<Integer> order = new ArrayList<Integer>(at);
        java.util.Collections.sort(order, java.util.Collections.reverseOrder());
        for (int i : order) cfg.devices.remove((int) i);
        DeviceOrder.resequence(cfg.devices);
        // 这里保持同步保存：写不进去要立刻按原位插回（撤销语义依赖同步结果）。
        // 一次删除只有这一次写，不随台数变化，所以不值得为它改成回调。
        if (!UiBackend.save(act, cfg)) {
            // 写不进去就按原位插回，状态机和语音都还没动，用户看不到任何副作用
            // v686：插回必须按下标升序 —— 入参顺序不是清单顺序时（米家侧墓碑记的是删除顺序，
            // 可以从下往上），逐个插回会把设备放到错误的位置，顺序被 resequence 固化。
            restore(cfg, gone, at);
            DeviceOrder.resequence(cfg.devices);
            return null;
        }
        List<DeleteReceipt> out = new ArrayList<DeleteReceipt>();
        boolean voiceRemoved = false;
        // v582：状态清理一次写完。原来每台 resetDevice 都跨进程把整份 state.json 读出来改一份再写回，
        // 批量删 20 台就是 20 次全量读改写（全在主线程），删完界面要愣一下。
        List<String> cleaned = new ArrayList<String>();
        for (int k = 0; k < gone.size(); k++) {
            SimDevice d = gone.get(k);
            if (d.did != null && !d.did.trim().isEmpty()) cleaned.add(d.did);
            if (VoiceRuleStore.removeForDevice(act, d.did, d.name)) voiceRemoved = true;
            out.add(new DeleteReceipt(d, at.get(k), voice, voiceRemoved));
        }
        StateBridge.resetDevices(act, cleaned);
        ConfigChannel.notifyConfigChanged(act);
        return out;
    }

    /**
     * 整台克隆 1–20 台，返回实际创建出来的设备（已追加进 cfg，调用方负责落库）。
     *
     * <p>与旧版首页克隆的区别只有一处：这里把「编号 / 后缀 / 新 did 集合」的循环收在一处，
     * 详情页和首页都走它，避免第二份实现又把「详情页强制加后缀」之类的分叉带回来。</p>
     */
    public static List<SimDevice> createCopies(SimConfig cfg, SimDevice src, int qty, boolean suffix) {
        List<SimDevice> created = new ArrayList<SimDevice>();
        if (cfg == null || src == null) return created;
        Set<String> taken = new HashSet<String>();
        Set<String> names = new HashSet<String>();
        for (SimDevice d : cfg.devices) {
            taken.add(d.did);
            if (d.name != null) names.add(d.name);
        }
        String base = SimDevice.plainName(src.name, src.model);
        boolean hasMap = hasHaMap(src);
        int count = Math.max(1, Math.min(20, qty));
        for (int i = 0; i < count; i++) {
            SimDevice copy = DeviceClone.of(src, taken, names);
            if (copy == null) break;
            int index = DeviceClone.copyIndex(base, names);
            if (hasMap && suffix) DeviceClone.suffixEntities(copy, index);
            cfg.devices.add(copy);
            copy.sort = cfg.size();
            taken.add(copy.did);
            names.add(copy.name);
            created.add(copy);
        }
        DeviceOrder.resequence(cfg.devices);
        return created;
    }

    /**
     * v565：单设备配置复制到剪贴板 —— 首页行菜单与详情页共用这一份。
     *
     * <p>以前两处各写一遍「取 JSON → 打码 token → 拼提示」，文案已经开始分叉
     * （一处带「（完整）」、一处的失败兜底不一样）。</p>
     */
    public static void exportOne(Activity act, SimDevice d, boolean redact) {
        if (act == null || d == null) return;
        try {
            org.json.JSONObject o = d.toJson();
            if (redact) o.put("token", "***REDACTED***");
            UiKit.copy(act, o.toString(2), "复制失败：没有内容", "米家单设备配置",
                    "已复制「" + (d.name == null || d.name.isEmpty() ? d.model : d.name)
                            + "」配置" + (redact ? "（令牌已脱敏）" : "（完整）"));
        } catch (Throwable t) {
            Toasts.show(act, Ui.fail(act, R.string.what_copy, t.getMessage()));
        }
    }

    /** 是否有 HA 映射；克隆确认框据此决定要不要显示「加实体后缀」。 */
    public static boolean hasHaMap(SimDevice src) {
        return src != null && src.extra != null && !src.extra.isEmpty()
                && src.extra.get("haMap") != null && !src.extra.get("haMap").trim().isEmpty();
    }

    /**
     * 克隆前的共用提醒：源设备引用的实体，现在还有哪几台设备在绑。
     *
     * <p>从 MainActivity 原样搬过来。首页和详情页共用同一个克隆对话框后，
     * 这段提醒不会因为入口不同而消失。</p>
     */
    public static String sharedEntityNote(SimConfig cfg, SimDevice src) {
        if (cfg == null || src == null || src.extra == null) return "";
        String raw = src.extra.get("haMap");
        if (raw == null || raw.trim().isEmpty()) return "";
        List<HaOverview.Entry> mine = HaOverview.parse(raw);
        HaOverview.Summary all = HaOverview.build(cfg.devices);
        StringBuilder sb = new StringBuilder();
        for (HaOverview.SharedEntity se : all.shared) {
            boolean referenced = false;
            for (HaOverview.Entry e : mine) {
                if (!e.broken && e.entity.equals(se.entity)) {
                    referenced = true;
                    break;
                }
            }
            if (!referenced) continue;
            sb.append("\n· ").append(se.entity).append(" 已有 ").append(se.deviceNames.size())
                    .append(" 台在绑：");
            for (int i = 0; i < se.deviceNames.size(); i++) {
                if (i > 0) sb.append("、");
                sb.append(se.deviceNames.get(i));
            }
        }
        if (sb.length() == 0) return "";
        return "\n\n提醒：这些 HA 实体已经在用，克隆后会再多一台。" + sb
                + "\n不想让两台抢同一个实体，就勾选上面的「加后缀」。";
    }

}
