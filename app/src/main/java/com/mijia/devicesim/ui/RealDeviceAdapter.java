/*
 * Author: Ctrl-Ling
 * Last Modified By: Ctrl-Ling
 * Last Modified At: 2026-12-20 13:45:00 +08:00
 */
package com.mijia.devicesim.ui;

import android.content.Context;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import com.mijia.devicesim.R;
import com.mijia.devicesim.core.ConfigChannel;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/**
 * v645：设备列表页「真实设备」那一段的只读清单。
 *
 * <p>数据只有一个来源：米家进程自己写下的 {@code files/realdevs.json}
 * （见 {@code DeviceListHook} 的采集段）。模块这边不改它、也不碰宿主数据库 ——
 * 这里做的只是把那份 JSON 按「昵称 + 型号 · did」摊成一列，让人能看见米家账号里
 * 到底有哪些真机。采集本身受「绑定真实设备」总开关控制，开关关着时这份清单就是空的，
 * 界面据此提示去看开关。
 *
 * <p>刻意不带拖拽、三点菜单和开关：名称、型号、开关都由米家自己管，
 * 模块对真设备只做「看得见」，改真设备的事另按需求接（换图标是下一步）。
 */
class RealDeviceAdapter extends RecyclerView.Adapter<RealDeviceAdapter.Holder> {

    /** 一台真实设备：清单里能拿到的只有这几项。字段全给默认空串，缺字段也不 NPE。*/
    static class Row {
        String did = "";
        String name = "";
        String model = "";
        String homeId = "";
        boolean shared;
    }

    private final List<Row> items = new ArrayList<Row>();

    void submit(List<Row> rows) {
        items.clear();
        if (rows != null) items.addAll(rows);
        notifyDataSetChanged();
    }

    /** 读米家真实设备清单。读不到/解析失败都返回空表，由界面给提示，不在这里弹。*/
    static List<Row> load(Context ctx) {
        List<Row> out = new ArrayList<Row>();
        String json = ConfigChannel.readRealDevs(ctx);
        if (json == null || json.isEmpty()) return out;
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
                r.shared = o.optBoolean("shared", false);
                if (r.name.isEmpty()) r.name = r.model.isEmpty() ? r.did : r.model;
                out.add(r);
            }
        } catch (Throwable ignored) {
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
        h.name.setText(r.name);
        StringBuilder sub = new StringBuilder();
        if (!r.model.isEmpty()) sub.append(r.model);
        if (!r.did.isEmpty()) {
            if (sub.length() > 0) sub.append("  ·  ");
            sub.append(r.did);
        }
        if (r.shared) {
            if (sub.length() > 0) sub.append("  ·  ");
            sub.append("共享");
        }
        h.sub.setText(sub);
    }

    @Override
    public int getItemCount() {
        return items.size();
    }

    static class Holder extends RecyclerView.ViewHolder {
        final TextView name;
        final TextView sub;

        Holder(View v) {
            super(v);
            name = v.findViewById(R.id.real_name);
            sub = v.findViewById(R.id.real_sub);
        }
    }
}
