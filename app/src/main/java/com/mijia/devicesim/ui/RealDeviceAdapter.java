/*
 * Author: Ctrl-Ling
 * Last Modified By: Ctrl-Ling
 * Last Modified At: 2026-12-21 00:30:00 +08:00
 */
package com.mijia.devicesim.ui;

import android.annotation.SuppressLint;
import android.content.Context;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import com.mijia.devicesim.R;
import com.mijia.devicesim.core.ConfigChannel;
import com.mijia.devicesim.core.ConfigRepository;
import com.mijia.devicesim.core.SimConfig;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * v645：设备列表页「真实设备」那一段的只读清单。
 *
 * <p>数据只有一个来源：米家进程自己写下的 {@code files/realdevs.json}
 * （见 {@code DeviceListHook} 的采集段）。模块这边不改它、也不碰宿主数据库 ——
 * 这里做的只是把那份 JSON 按「昵称 + 真机标签 + 型号/家庭/房间」摊成一列。
 * 采集本身受「绑定真实设备」总开关控制，开关关着时这份清单就是空的，界面据此提示。
 *
 * <p>v646：采集段开始一并写 {@code roomId}，这一页才有「家庭 / 房间」两级筛选 ——
 * 家庭与房间的显示名仍从 {@code homes.json} 取，设备归属只认 realdevs 里那两列。
 * 刻意不带拖拽、三点菜单和开关：名称、型号、开关都由米家管。
 */
class RealDeviceAdapter extends RecyclerView.Adapter<RealDeviceAdapter.Holder> {

    /** 一台真实设备：清单里能拿到的只有这几项。字段全给默认空串，缺字段也不 NPE。*/
    static class Row {
        String did = "";
        String name = "";
        String model = "";
        String homeId = "";
        String roomId = "";
        boolean shared;
        /** v658：父设备 did —— 多键开关的按键、情境面板的情景开关都是独立 did 的虚拟设备。*/
        String parentId = "";
        /** v658：是不是子设备（有 parentId 或宿主 isSubDevice() 为真）。*/
        boolean sub;
        /** v658：折叠显示时，这一行下面是几个被收起来的按键。*/
        int subCount;
    }

    /** v653：点一行弹「换图标」等操作的回调；行本身还是只读的，动作全在菜单里。*/
    interface OnRowAction {
        void onRow(Row row);
    }

    private OnRowAction onRowAction;

    void setOnRowAction(OnRowAction l) {
        onRowAction = l;
    }

    /** v656：按住行首把手时由外界（MainActivity 的 ItemTouchHelper）接手拖拽。*/
    interface OnDragStart {
        void start(RecyclerView.ViewHolder holder);
    }

    private OnDragStart onDragStart;

    void setOnDragStart(OnDragStart l) {
        onDragStart = l;
    }

    private final List<Row> items = new ArrayList<Row>();
    private Map<String, String> homeNames = new HashMap<String, String>();
    private Map<String, String> roomNames = new HashMap<String, String>();
    /** v655：家庭/房间是否已经筛到具体值 —— 筛到具体值的那一维不再写进行内第二行。*/
    private boolean homeFiltered;
    private boolean roomFiltered;

    /** v655：与模拟设备那一段同一条规则，由调用方在提交前告知当前筛选状态。*/
    void setScope(boolean homeFiltered, boolean roomFiltered) {
        this.homeFiltered = homeFiltered;
        this.roomFiltered = roomFiltered;
    }

    /**
     * 换一批判表。家庭名 / 房间名由调用方一起给（都来自 homes.json），
     * 没有就给空表 —— 行里只显示型号，不会显示一串 id。
     */
    void submit(List<Row> rows, Map<String, String> homes, Map<String, String> rooms) {
        items.clear();
        if (rows != null) items.addAll(rows);
        homeNames = homes == null ? new HashMap<String, String>() : homes;
        roomNames = rooms == null ? new HashMap<String, String>() : rooms;
        notifyDataSetChanged();
    }

    /** 读米家真实设备清单。读不到/解析失败都返回空表，由界面给提示，不在这里弹。*/
    static List<Row> load(Context ctx) {
        List<Row> out = new ArrayList<Row>();
        String json = ConfigChannel.readRealDevs(ctx);
        if (json == null || json.isEmpty()) {
            return out;
        }
        try {
            JSONArray arr = new JSONArray(json);
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                Row r = new Row();
                r.did = o.optString("did").trim();
                if (r.did.isEmpty()) continue;
                r.model = o.optString("model").trim();
                r.name = o.optString("name").trim();
                r.homeId = o.optString("homeId").trim();
                r.roomId = o.optString("roomId").trim();
                r.shared = o.optBoolean("shared", false);
                r.parentId = o.optString("parentId", "").trim();
                r.sub = o.optBoolean("isSub", false) || !r.parentId.isEmpty();
                if (r.name.isEmpty()) r.name = r.model.isEmpty() ? r.did : r.model;
                out.add(r);
            }
        } catch (Throwable ignored) {
            // 半截清单：能读多少算多少
        }
        // v656：按 config.json 的 realOrder 排；没排过的排在后面、彼此仍保持米家原顺序
        // （Collections.sort 是稳定排序，realRank 相同的元素不会互相换位）
        SimConfig cfg = ConfigRepository.current();
        if (cfg != null && !cfg.realOrder.isEmpty()) {
            final SimConfig c = cfg;
            java.util.Collections.sort(out, (a, b) -> Integer.compare(c.realRank(a.did), c.realRank(b.did)));
        }
        return out;
    }

    @NonNull
    @Override
    public Holder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        View v = LayoutInflater.from(parent.getContext())
                .inflate(R.layout.item_real_device, parent, false);
        return new Holder(v);
    }

    @Override
    public void onBindViewHolder(@NonNull Holder h, int position) {
        Row r = items.get(position);
        SimConfig cfg = ConfigRepository.current();
        String alias = cfg == null ? "" : cfg.realName(r.did);
        h.name.setText(alias.isEmpty() ? r.name : alias);
        h.meta.setText(metaOf(r));
        bindIcon(h, r);
        View.OnClickListener open = v -> {
            int p = h.getAdapterPosition();
            if (p == RecyclerView.NO_POSITION || onRowAction == null) return;
            onRowAction.onRow(items.get(p));
        };
        h.itemView.setOnClickListener(open);
        h.itemView.setOnLongClickListener(v -> {
            open.onClick(v);
            return true;
        });
    }

    /**
     * v655：行首设备图恒显示 —— 换过的图标优先，没换过按型号取内置图标包，
     * 都取不到才回退米家云端产品图（{@link RowIcon} 里异步解码 + 内存缓存）。
     * v653 是「换过才露一块、没换过整块 GONE」，同一份列表里一半有图一半没图，
     * 现在统一成每行都有位置。
     */
    private void bindIcon(Holder h, Row r) {
        if (h.icon == null) return;
        SimConfig cfg = ConfigRepository.current();
        String id = cfg == null ? "" : cfg.realIcon(r.did);
        int px = Math.round(40f * h.icon.getResources().getDisplayMetrics().density);
        RowIcon.bind(h.icon, id, r.model, px);
    }

    /**
     * 第二行灰字：型号 · 房间 · 家庭（拿不到名字的那几项直接不写，不留空段）。
     *
     * <p>v655：已经筛到具体值的维度不再重复 —— 选具体家庭时只留房间，
     * 家庭与房间都选具体时就只剩型号，两维都在「全部」时照旧全写。
     */
    private String metaOf(Row r) {
        StringBuilder sb = new StringBuilder();
        append(sb, r.model);
        // v658：子设备标出来源，用户才知道这行为什么跟主设备同型号；
        // 父设备标出被收起来的按键数，需要逐键改图标时才知道点哪台去展开
        if (r.sub) append(sb, "按键");
        else if (r.subCount > 0) append(sb, "含 " + r.subCount + " 键");
        String room = roomNames.get(r.roomId);
        if (room == null && r.shared) room = "共享设备";
        if (!roomFiltered) append(sb, room);
        if (!homeFiltered) append(sb, homeNames.get(r.homeId));
        return sb.toString();
    }

    private static void append(StringBuilder sb, String part) {
        if (part == null || part.trim().isEmpty()) return;
        if (sb.length() > 0) sb.append("  ·  ");
        sb.append(part.trim());
    }

    @Override
    public int getItemCount() {
        return items.size();
    }

    /** v656：拖拽后行序变化，内部表跟着换位（否则下一次 bind 会把别的设备套到这一行上）。*/
    void moveRow(int from, int to) {
        if (from < 0 || to < 0 || from >= items.size() || to >= items.size()) return;
        items.add(to, items.remove(from));
        notifyItemMoved(from, to);
    }

    /** 当前可见行的 did 顺序（拖完写回 config 用）。*/
    List<String> dids() {
        List<String> out = new ArrayList<String>(items.size());
        for (Row r : items) out.add(r.did);
        return out;
    }

    class Holder extends RecyclerView.ViewHolder {
        final TextView name;
        final TextView meta;
        /** v653 起：行首设备图（v656 起恒显示，换过的图标 → 型号内置 → 云端兜底）。*/
        final ImageView icon;
        /** v656：行首排序把手，按住即拖。*/
        final TextView drag;

        @SuppressLint("ClickableViewAccessibility")
        Holder(View v) {
            super(v);
            name = v.findViewById(R.id.real_name);
            meta = v.findViewById(R.id.real_meta);
            icon = v.findViewById(R.id.real_icon);
            drag = v.findViewById(R.id.real_drag);
            if (drag != null) {
                drag.setOnTouchListener((view, event) -> {
                    if (event.getActionMasked() == android.view.MotionEvent.ACTION_DOWN
                            && onDragStart != null) {
                        onDragStart.start(Holder.this);
                    }
                    return false;
                });
            }
        }
    }
}
