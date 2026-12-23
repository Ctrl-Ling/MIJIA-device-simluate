/*
 * Author: Ctrl-Ling
 * Last Modified By: Ctrl-Ling
 * Last Modified At: 2026-12-18 02:48:00 +08:00
 */
package com.mijia.devicesim.ui;

import android.content.Context;
import android.util.TypedValue;

import androidx.core.content.ContextCompat;

/**
 * 界面构件与换算的统一入口（Ui）。
 *
 * <p>v546 划清与 {@link UiKit} 的分工，避免新代码放错地方：</p>
 * <ul>
 *   <li><b>Ui</b>：造界面骨架 —— dp / 颜色 / 字号阶梯 / text / card / pillButton / confirm / info；</li>
 *   <li><b>UiKit</b>：改现有控件的样子 —— 胶囊皮肤（styleChip）、图标着色、下拉皮肤、复制到剪贴板。</li>
 * </ul>
 * <p>判断标准：新建一个视图走 Ui；把一个已有视图套成统一皮肤、或做一次性交互走 UiKit。</p>
 *
 * <p>v507 收口：这个模块里 {@code dp()} 曾在 8 个类里各写一份，算法还有三种变体
 * （{@code density * v}、{@code TypedValue.applyDimension}、{@code v * density + 0.5f}）。
 * 物理结果一致，但以后要调整（比如接 densityDpi 或做平板适配）得改 8 处。
 * 现在统一走这里，各页面的 {@code dp()} 保留方法名只为不动几百个调用点。
 */
public final class Ui {

    /** 弹窗里的四种提示色。以前散成 0xFF2E7D32 / 0xFFC62828 / 0xFFB26A00 / 0xFF888888 字面量。*/
    public static final int OK_COLOR = 0xFF2E7D32;
    public static final int ERR_COLOR = 0xFFC62828;
    public static final int WARN_COLOR = 0xFFB26A00;
    /** v557：提示文字统一跟全局次要色 ink_muted(#5C6B7A)，不再单独调一套灰。*/
    public static final int DIM_COLOR = 0xFF5C6B7A;
    public static final int NOTE_COLOR = 0xFF5C6B7A;

    /**
     * v558：控件高度三档，跟 dimens.xml 的 control_h(44) 是同一个数。
     *
     * <p>以前这 14 处直接写 44、2 处写 30，改一档要 grep 全工程还得靠猜哪几处是真高度。
     * 命名之后「这是什么」写在调用点上，视觉一致性有据可依。</p>
     */
    public static final int H_CONTROL = 44;
    public static final int H_CONTROL_SM = 30;
    /** 子层级缩进：卡片内「详细说明 / 来源行」统一比标题右移 30dp。*/
    public static final int INDENT_SUB = 30;
    /** 列表行内图标边长。*/
    public static final int ICON_MD = 48;

    private Ui() {
    }

    public static int dp(Context ctx, int v) {
        if (ctx == null) return v;
        return Math.round(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, v, ctx.getResources().getDisplayMetrics()));
    }

    /** 语义「正常 / 成功」绿（v555）：体检页以前用 accent_deep，和弹窗成功色不是同一个绿。*/
    public static int ok(Context ctx) {
        return OK_COLOR;
    }

    /**
     * 正文主色（v533）：{@code Ui.ink(this)} 在设备编辑页写过 42 次，
     * 换色值时得逐处找；统一从这里取。
     */
    public static int ink(Context ctx) {
        return androidx.core.content.ContextCompat.getColor(ctx, com.mijia.devicesim.R.color.ink);
    }

    /** 次级文字色（v534）：以前 29 处直接 getColor(R.color.ink_muted)，和 ink 一样收口到这里。 */
    public static int muted(Context ctx) {
        return androidx.core.content.ContextCompat.getColor(ctx, com.mijia.devicesim.R.color.ink_muted);
    }

    /**
     * 警告色（v537）：琥珀 #B26A00。
     *
     * <p>以前体检页、语音页的警告色取过一个单独的红色资源，
     * 和失败色 {@link #ERR_COLOR} 完全同值 —— 黄色警告项显示成红色，黄红分不开。
     * v535 只把失败那一半改了名字，警告这半边一直是红的；这里补上真正的警告色。
     */
    public static int warn(Context ctx) {
        return WARN_COLOR;
    }

    /* v535：主色收口 —— 体检页、语音页各抄了一套 C_ACCENT 常量，取的是同一个资源。
       其余语义色（ok/warn/err）本来就是 Ui 里的常量，页面直接用，不用再取一次。 */
    public static int accent(Context ctx) {
        return androidx.core.content.ContextCompat.getColor(ctx, com.mijia.devicesim.R.color.accent);
    }

    /** 深主色（accent_deep）：标题、强调文字用的那一档。 */
    public static int accentDeep(Context ctx) {
        return androidx.core.content.ContextCompat.getColor(ctx, com.mijia.devicesim.R.color.accent_deep);
    }

    /**
     * 弹窗「取消」按钮的文案（v533）：以前 21 处在各自类里写死字面量「取消」，
     * 只有这里走 {@code android.R.string.cancel}；系统语言是英文时，同一个流程里
     * 可能一个按钮写着 Cancel、另一个写着「取消」。统一取系统资源。
     */
    public static CharSequence cancelText(Context ctx) {
        if (ctx == null) return "取消";
        return ctx.getResources().getText(android.R.string.cancel);
    }

    /**
     * v568：所有「没做成」的提示统一走这里，格式固定为<b>{动作}失败：{原因}</b>。
     *
     * <p>以前同一个原因有十几种说法：「保存失败，房间没有改（检查存储权限）」「保存失败（配置未就绪）」
     * 「保存失败，没有覆盖」「克隆失败：配置写不进去」……用户看不出这些其实是同一件事，
     * 也看不出该去修什么。现在只保留一套原因词（见 {@code fail_*} 资源），动作词也走资源。</p>
     */
    public static String fail(Context ctx, int actionRes, int reasonRes) {
        if (ctx == null) return "";
        return ctx.getString(com.mijia.devicesim.R.string.fail_format,
                ctx.getString(actionRes), ctx.getString(reasonRes));
    }

    /** 同上，原因是一段现成的文本（异常 message、具体数字等）。*/
    public static String fail(Context ctx, int actionRes, CharSequence reason) {
        if (ctx == null) return "";
        String r = reason == null || reason.length() == 0
                ? ctx.getString(com.mijia.devicesim.R.string.fail_unknown)
                : reason.toString();
        return ctx.getString(com.mijia.devicesim.R.string.fail_format,
                ctx.getString(actionRes), r);
    }

    /**
     * 「写不进配置」的快捷口径：本地已经改过、但持久化失败，等于这次操作没生效。
     *
     * <p>注意措辞只说「配置通道不可用」——模块只申请了 INTERNET / TRANSMIT_IR，
     * 从来没有存储权限，以前让人「检查存储权限」是彻底指错方向。</p>
     */
    public static String saveFail(Context ctx, int actionRes) {
        // v676：把 Provider / 本地镜像两头的失败原文带上。「配置通道不可用」这句话
        // 在用户侧等于没说 —— 到底是拒写、异常、还是磁盘满了，只有原文能指方向。
        String why = null;
        try {
            why = com.mijia.devicesim.core.ConfigRepository.lastSaveError();
        } catch (Throwable ignored) {
        }
        if (why == null || why.isEmpty()) {
            return fail(ctx, actionRes, com.mijia.devicesim.R.string.fail_channel);
        }
        return fail(ctx, actionRes, why);
    }

    /**
     * 页面里的「玻璃卡」容器（v529 收口）。
     *
     * <p>体检页和语音页各自写了一份一模一样的：{@code bg_glass_card_faint} 底、
     * 14dp 内边距、10dp 卡间距。两处只要有一边改刻度，同一屏里就会出现两种卡片。
     */
    public static android.widget.LinearLayout card(Context ctx) {
        android.widget.LinearLayout c = new android.widget.LinearLayout(ctx);
        c.setOrientation(android.widget.LinearLayout.VERTICAL);
        c.setBackgroundResource(com.mijia.devicesim.R.drawable.bg_glass_card_faint);
        int p = dp(ctx, 14);
        c.setPadding(p, p, p, p);
        android.widget.LinearLayout.LayoutParams lp2 =
                new android.widget.LinearLayout.LayoutParams(
                        android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                        android.view.ViewGroup.LayoutParams.WRAP_CONTENT);
        lp2.bottomMargin = dp(ctx, 10);
        c.setLayoutParams(lp2);
        return c;
    }

    /**
     * v559：常用微间距（dp）。
     *
     * <p>代码里拼视图时 {@code Ui.dp(this, Ui.SPACE_S)} / {@code 6} / {@code 10} 这类数字散在
     * 两百多处，改一次整体松紧就得全局搜数字，也看不出哪几个是同一档。这里把 6 档
     * 定死：与 {@code res/values/dimens.xml} 的 space_* 同值，两边对得上。</p>
     */
    public static final int SPACE_XS = 2;
    public static final int SPACE_S = 4;
    public static final int SPACE_SM = 6;
    public static final int SPACE_M = 8;
    public static final int SPACE_L = 10;
    public static final int SPACE_XL = 12;

    /**
     * v638：把字符串里的 IPv4 打码成 {@code 192.168.•••.•••}（保留前两段，排障还看得出网段）。
     *
     * <p>为什么要它：用户反馈截图里会带出 HA 的局域网地址，问能不能在截图时自动打码。
     * 系统截屏是别的进程拍的，应用既拦不到也改不了那张图（除非整屏 FLAG_SECURE，
     * 那等于禁止截图）；能做的是<b>让界面上本来就不出现明文</b> —— 所有「展示用」的
     * 地址统一过这里，输入框里仍留原文（要编辑）。</p>
     */
    public static String maskIp(String s) {
        if (s == null || s.isEmpty()) return s;
        return s.replaceAll("(\\d{1,3})\\.(\\d{1,3})\\.\\d{1,3}\\.\\d{1,3}",
                "$1.$2.•••.•••");
    }

    /**
     * 药丸按钮（v532 收口）。
     *
     * <p>XML 侧由 {@code @style/Widget.MijiaSim.Button.Pill} 定义：13sp、最小高 44dp、
     * 左右内边距 14dp、最小宽 0、去掉水波纹的状态动画。代码侧此前有 4 份各写一遍的工厂：
     * 语音页 13sp/左右 14、体检页 13sp/左右 12、设备编辑页 14sp/最小高 44、HA 设置面板
     * 只设背景不设字号。同一屏里并排就能看出宽度差；而且四份都没设最小宽，短标签
     * （「删」「保存」）会被 Button 默认的最小宽撑到 88dp 附近，跟 XML 药丸对不上。
     * 现在照 style 逐项复现一份，四处统一调用这里。
     */
    public static android.widget.Button pillButton(Context ctx, CharSequence label) {
        // v638：药丸统一最大宽度 = 屏宽 − 2×28dp。
        // 28 = 页面 14dp 内边距 + 卡片 14dp 内边距，也就是「一键补齐缺失口令」那条
        // 卡片内通栏药丸的实际宽度。以前页面级按钮是 14dp 贴边、卡片内是 28dp，
        // 同一屏里两种宽度；现在一律不超过这条线，超出部分由下面挂上时补的居中补齐。
        final int cap = Math.max(0, ctx.getResources().getDisplayMetrics().widthPixels - 2 * dp(ctx, 28));
        android.widget.Button b = new android.widget.Button(ctx) {
            @Override
            protected void onMeasure(int widthSpec, int heightSpec) {
                int size = MeasureSpec.getSize(widthSpec);
                int mode = MeasureSpec.getMode(widthSpec);
                if (cap > 0 && mode != MeasureSpec.UNSPECIFIED && size > cap) {
                    widthSpec = MeasureSpec.makeMeasureSpec(cap, mode);
                }
                super.onMeasure(widthSpec, heightSpec);
            }
        };
        b.setText(label);
        textSize(b, 13f);
        b.setBackgroundResource(com.mijia.devicesim.R.drawable.bg_glass_pill);
        b.setTextColor(androidx.core.content.ContextCompat.getColorStateList(
                ctx, com.mijia.devicesim.R.color.button_text));
        b.setAllCaps(false);
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        b.setMinimumHeight(dp(ctx, 44));
        int h = dp(ctx, 14), v = dp(ctx, 6);
        b.setPadding(h, v, h, v);
        b.setStateListAnimator(null);
        // 被削窄之后不能贴左：父容器支持 gravity 就在挂上时补一份水平居中
        b.addOnAttachStateChangeListener(new android.view.View.OnAttachStateChangeListener() {
            @Override
            public void onViewAttachedToWindow(android.view.View v) {
                android.view.ViewGroup.LayoutParams lp = v.getLayoutParams();
                if (lp instanceof android.widget.LinearLayout.LayoutParams) {
                    ((android.widget.LinearLayout.LayoutParams) lp).gravity = android.view.Gravity.CENTER_HORIZONTAL;
                    v.setLayoutParams(lp);
                } else if (lp instanceof android.widget.FrameLayout.LayoutParams) {
                    ((android.widget.FrameLayout.LayoutParams) lp).gravity = android.view.Gravity.CENTER_HORIZONTAL;
                    v.setLayoutParams(lp);
                }
            }

            @Override
            public void onViewDetachedFromWindow(android.view.View v) {
                // 无需处理
            }
        });
        return b;
    }
    /**
     * 破坏性操作的确认框（v530 收口）。
     *
     * <p>删设备、清空抓码、整表覆盖导入这类「一步点错就丢数据」的动作，以前各处手写
     * {@code AlertDialog.Builder}：有的只放一个正按钮、有的把「取消」放右边、有的忘了
     * 加负按钮，样式和语义都靠各人记。统一到这里：取消在左、动作在右、点外面不关闭。
     * 普通的选择/输入框不收，调用点太多且样式本来就各异。
     */
    public static void confirm(android.app.Activity act, CharSequence title, CharSequence msg,
                              CharSequence okText, Runnable onOk) {
        confirm(act, title, msg, okText, onOk, null);
    }

    /** 同上，另带「取消/关闭」时的回调（比如中断导入队列）。 */
    public static void confirm(android.app.Activity act, CharSequence title, CharSequence msg,
                              CharSequence okText, Runnable onOk, Runnable onCancel) {
        confirm(act, title, msg, okText, null, onOk, onCancel);
    }

    /**
     * v545：负按钮文案可定的版本。
     *
     * <p>「返回修改」「保留设备」「换回原设置」这些比「取消」更贴切的收尾，以前只能绕开
     * {@link #confirm} 手写一遍 Builder；结果同一类对话框一半走这里、一半各写各的。
     * {@code cancelLabel} 为 null/空时仍取系统的「取消」。</p>
     */
    public static void confirm(android.app.Activity act, CharSequence title, CharSequence msg,
                              CharSequence okText, CharSequence cancelLabel,
                              Runnable onOk, Runnable onCancel) {
        androidx.appcompat.app.AlertDialog.Builder b =
                new androidx.appcompat.app.AlertDialog.Builder(act);
        if (title != null && title.length() > 0) b.setTitle(title);
        b.setMessage(msg)
                .setPositiveButton(okText, (d, w) -> {
                    if (onOk != null) onOk.run();
                })
                .setNegativeButton(cancelLabel == null || cancelLabel.length() == 0
                        ? cancelText(act) : cancelLabel, (d, w) -> {
                    if (onCancel != null) onCancel.run();
                })
                .setCancelable(true);
        b.show();
    }

    /**
     * v549：搜索框的统一构件 —— 首页、HA 映射总览、语音指令表原先各写一份。
     *
     * <p>外壳统一半透白输入底、内边距 14/8，输入 13sp，右侧「清除」12sp 随有无内容显隐，
     * 命中/筛出计数 12sp 挂在末尾。调用方只管往 {@link Holder#row} 里放，
     * 再给 {@link Holder#box} 挂自己的过滤逻辑。</p>
     */
    public static final class SearchRow {
        public final android.widget.LinearLayout row;
        public final android.widget.EditText box;
        public final android.widget.TextView clear;
        public final android.widget.TextView count;

        SearchRow(android.widget.LinearLayout row, android.widget.EditText box,
                  android.widget.TextView clear, android.widget.TextView count) {
            this.row = row;
            this.box = box;
            this.clear = clear;
            this.count = count;
        }
    }

    public static SearchRow searchRow(Context ctx, String hint) {
        android.widget.LinearLayout row = new android.widget.LinearLayout(ctx);
        row.setOrientation(android.widget.LinearLayout.HORIZONTAL);
        row.setGravity(android.view.Gravity.CENTER_VERTICAL);
        row.setBackgroundResource(com.mijia.devicesim.R.drawable.bg_glass_pill_input);
        row.setPadding(dp(ctx, 14), 0, dp(ctx, 8), 0);
        row.setMinimumHeight(dp(ctx, 44));

        UiInput box = new UiInput(ctx);
        box.setSingleLine(true);
        box.setHint(hint);
        box.setBackground(null);
        box.setTextSize(13);
        box.setTextColor(ink(ctx));
        box.setHintTextColor(muted(ctx));
        box.setPadding(0, dp(ctx, 8), 0, dp(ctx, 8));
        row.addView(box, new android.widget.LinearLayout.LayoutParams(
                0, android.widget.LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        android.widget.TextView clear = text(ctx, "清除", 12, false, muted(ctx));
        clear.setPadding(dp(ctx, 8), dp(ctx, 6), dp(ctx, 6), dp(ctx, 6));
        clear.setClickable(true);
        clear.setVisibility(android.view.View.GONE);
        row.addView(clear);

        android.widget.TextView count = text(ctx, "", 12, false, muted(ctx));
        count.setPadding(dp(ctx, 6), 0, 0, 0);
        count.setVisibility(android.view.View.GONE);
        row.addView(count);

        clear.setOnClickListener(v -> box.setText(""));
        box.addTextChangedListener(new android.text.TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) { }
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) { }
            @Override public void afterTextChanged(android.text.Editable e) {
                clear.setVisibility(e != null && e.length() > 0
                        ? android.view.View.VISIBLE : android.view.View.GONE);
            }
        });
        return new SearchRow(row, box, clear, count);
    }

    /**
     * v549：单选列表弹窗的唯一入口。
     *
     * <p>行菜单、选择家庭/房间/网关、恢复哪一版、导入来源……原先 18 处各写一份
     * {@code new AlertDialog.Builder(...).setItems(...)}，有的加取消、有的不加，
     * 标题字号与关闭行为也各不相同。这里统一成「标题 + 列表 + 取消」，列表项回调
     * 仍拿到 dialog，方便需要「先关再弹下一层」的调用点自己 {@code dismiss()}。</p>
     */
    public static void list(android.content.Context act, CharSequence title, CharSequence[] items,
                            android.content.DialogInterface.OnClickListener onClick) {
        list(act, title, null, items, onClick);
    }

    /**
     * 同上，列表上面再带一段说明文字（型号库长按菜单要先把 spec 概况摆出来）。
     *
     * <p>v661：说明<b>不能</b>再走 {@code setMessage} —— 与 {@code setItems} 同时用时，
     * 部分机型只渲染说明、列表项整块消失，只剩一个「取消」，等于没法选。
     * v633 在导出弹窗上踩过一次（当时改成两个按钮绕开），v660 的「移动到房间」
     * 又踩了同一个坑：用户看到的正是「说明 + 取消」，一个房间都选不到。
     * 现在说明改成列表的**不可点表头**，一条 ListAdapter 同时承载说明与选项，
     * 不再依赖「message 与 items 能不能共存」这种机型差异。
     */
    public static void list(android.content.Context act, CharSequence title, CharSequence msg,
                            CharSequence[] items,
                            android.content.DialogInterface.OnClickListener onClick) {
        if (act == null || items == null) return;
        androidx.appcompat.app.AlertDialog.Builder b =
                new androidx.appcompat.app.AlertDialog.Builder(act);
        if (title != null && title.length() > 0) b.setTitle(title);
        if (msg != null && msg.length() > 0) {
            final CharSequence[] merged = new CharSequence[items.length + 1];
            merged[0] = msg;
            System.arraycopy(items, 0, merged, 1, items.length);
            b.setAdapter(new HeaderListAdapter(act, merged), (d, which) -> {
                if (which <= 0) return;          // 表头不是选项，点了不关窗
                onClick.onClick(d, which - 1);
            }).setNegativeButton(cancelText(act), null)
                    .setCancelable(true)
                    .show();
            return;
        }
        b.setItems(items, onClick)
                .setNegativeButton(cancelText(act), null)
                .setCancelable(true)
                .show();
    }

    /**
     * v661：带说明表头的列表适配器。
     *
     * <p>第 0 项是说明，画成次要色的多行文字、不响应点击（{@link #isEnabled} 返回 false，
     * 系统就不会把它当选项、也不会在点击时关窗）；其余项与 {@code setItems} 的行高一致。
     */
    private static final class HeaderListAdapter extends android.widget.ArrayAdapter<CharSequence> {

        HeaderListAdapter(android.content.Context ctx, CharSequence[] rows) {
            super(ctx, android.R.layout.simple_list_item_1, rows);
        }

        @Override
        public boolean areAllItemsEnabled() {
            return false;
        }

        @Override
        public boolean isEnabled(int position) {
            return position > 0;
        }

        /**
         * v662：表头与选项分成两种 view type，让 ListView 的回收池也分开。
         *
         * <p>只用 {@link #getView} 给第 0 项改颜色/内边距是不够的：那一行滚出屏幕后会被
         * 回收给普通选项复用，于是普通的房间项带着表头的 20dp 内边距和 13sp 灰字出来 ——
         * 「移动到房间」这种一屏放得下的弹窗看不出来，设备多的家庭/房间列表一眼就错位。
         * 分 type 之后两种行各自回收，样式不会串。
         */
        @Override
        public int getViewTypeCount() {
            return 2;
        }

        @Override
        public int getItemViewType(int position) {
            return position == 0 ? 0 : 1;
        }

        @Override
        public android.view.View getView(int position, android.view.View convertView,
                                         android.view.ViewGroup parent) {
            android.view.View v = super.getView(position, convertView, parent);
            if (!(v instanceof android.widget.TextView)) return v;
            android.widget.TextView tv = (android.widget.TextView) v;
            if (position == 0) {
                tv.setTextColor(DIM_COLOR);
                tv.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 13f);
                int pad = dp(tv.getContext(), 20);
                tv.setPadding(pad, pad, pad, dp(tv.getContext(), 8));
            }
            return v;
        }
    }

    /**
     * v563：导出前的「要不要脱敏」只留一个实现。
     *
     * <p>以前首页用 AlertDialog（推荐项在正位）、详情页用列表（「完整」排在第一个），
     * 同一个问题两套按钮顺序，点错一次就把带令牌的配置发出去了。统一成一份：
     * 列表第一项永远是「脱敏」。</p>
     *
     * @param then true = 脱敏，false = 完整
     */
    public static void redactChoice(android.content.Context ctx,
                                    java.util.function.Consumer<Boolean> then) {
        redactChoice(ctx, null, null, then);
    }

    /**
     * v567：脱敏询问的通用版（标题 / 补充说明可换，按钮顺序与措辞不变）。
     *
     * <p>诊断包那边自己建了两个 {@code AlertDialog}，用正/负键摆「脱敏 / 完整」，
     * 而首页、详情页走的是这份列表（「完整」排第二）。同一个问题三种摆法，
     * 点错一次就是带令牌的文件外传，所以只留这一份实现。</p>
     */
    public static void redactChoice(android.content.Context ctx, CharSequence title,
                                    CharSequence extra, java.util.function.Consumer<Boolean> then) {
        if (ctx == null) return;
        // v633：原来用 setMessage + setItems 的列表弹窗，实测在部分机型上列表项不渲染
        // （只剩说明和「取消」，等于选不了）。改成两个明确的按钮，说明压到两行。
        String msg = "脱敏：HA 令牌、设备 token 打码，可外发求助。\n"
                + "完整：保留令牌，仅自己备份，别外传。";
        if (extra != null && extra.length() > 0) msg += "\n" + extra;
        new androidx.appcompat.app.AlertDialog.Builder(ctx)
                .setTitle(title == null ? "导出：要脱敏吗？" : title)
                .setMessage(msg)
                .setPositiveButton("脱敏导出", (d, w) -> {
                    if (then != null) then.accept(Boolean.TRUE);
                })
                .setNeutralButton("完整导出", (d, w) -> {
                    if (then != null) then.accept(Boolean.FALSE);
                })
                .setNegativeButton(cancelText(ctx), null)
                .show();
    }

    /**
     * v548：筛选胶囊的唯一工厂。首页分段控件、映射总览、编辑页原先各写一份，
     * 字号 12/13sp、高度 30/32dp、未选中底色也不一样；现在尺寸与皮肤只在这里定。
     *
     * <p>未选中用半透白药丸，选中态由 {@link #chipState} 切成主色实心 + 白字。</p>
     */
    public static android.widget.TextView chip(Context ctx, CharSequence label) {
        android.widget.TextView t = new android.widget.TextView(ctx);
        t.setText(label);
        textSize(t, 13);
        t.setGravity(android.view.Gravity.CENTER);
        t.setSingleLine(true);
        t.setPadding(dp(ctx, 12), 0, dp(ctx, 12), 0);
        t.setMinHeight(dp(ctx, 32));
        t.setMinimumHeight(dp(ctx, 32));
        t.setClickable(true);
        // 选中/未选中皮肤只有 UiKit.chip 一处实现，这里不再自己设背景与字色
        UiKit.chip(t, false, com.mijia.devicesim.R.drawable.bg_glass_pill,
                com.mijia.devicesim.R.color.ink_muted);
        return t;
    }

    /** 胶囊选中 / 未选中两态；皮肤实现统一在 {@link UiKit#chip}。*/
    public static void chipState(android.widget.TextView t, boolean on) {
        if (t == null) return;
        UiKit.chip(t, on, com.mijia.devicesim.R.drawable.bg_glass_pill,
                com.mijia.devicesim.R.color.ink_muted);
    }

    /** 统一的小标题/说明文字工厂：字号（sp）、是否加粗、颜色。*/
    public static android.widget.TextView text(Context ctx, String s, int sp, boolean bold, int color) {
        android.widget.TextView tv = new android.widget.TextView(ctx);
        tv.setText(s);
        textSize(tv, sp);
        tv.setTextColor(color);
        tv.getPaint().setFakeBoldText(bold);
        tv.setGravity(android.view.Gravity.START);
        return tv;
    }

    /**
     * v545：字号阶梯的唯一入口（对应 {@code res/values/dimens.xml} 的 text_10…text_24）。
     *
     * <p>此前代码里散着 68 处 {@code setTextSize}，其中 11.5、10.5 这种半档值在
     * 12sp 的说明文字旁边一眼能看出大小不一；而 dimens 里那十档只有 XML 在用。
     * 现在所有代码侧字号都过这里：先归到最近档位，再按 SP 设上去，档位表只此一份。</p>
     */
    public static void textSize(android.widget.TextView tv, float sp) {
        if (tv == null) return;
        tv.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, snapSp(sp));
    }

    /** 字号档位（与 dimens 的 text_10…text_24 一一对应）。*/
    private static final int[] SP_STEPS = {10, 11, 12, 13, 14, 15, 16, 18, 20, 24};

    /** 归到最近档位；正好卡在两档中间时取大一档（宁可稍大也别糊）。*/
    public static int snapSp(float sp) {
        if (sp <= SP_STEPS[0]) return SP_STEPS[0];
        int last = SP_STEPS.length - 1;
        if (sp >= SP_STEPS[last]) return SP_STEPS[last];
        int best = SP_STEPS[0];
        float bestGap = Math.abs(sp - best);
        for (int s : SP_STEPS) {
            float gap = Math.abs(sp - s);
            if (gap < bestGap || (gap == bestGap && s > best)) {
                best = s;
                bestGap = gap;
            }
        }
        return best;
    }

    /**
     * 统一玻璃弹窗窗口：透明底、横向铺满、纵向按内容。
     *
     * <p>v600：直接改窗口参数，不再等 {@code OnShowListener}。以前 show 之后才改宽高，
     * 入场动画刚起步窗口就被要求重新布局，第一帧动画容易掉一帧。
     */
    public static void glassWindow(androidx.appcompat.app.AlertDialog dlg) {
        applyGlassWindow(dlg);
    }

    /** 套用玻璃弹窗窗口参数；show() 之前调，窗口创建时就按这套参数量第一帧。*/
    public static void applyGlassWindow(androidx.appcompat.app.AlertDialog dlg) {
        if (dlg == null) return;
        android.view.Window w = dlg.getWindow();
        if (w == null) return;
        w.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(
                android.graphics.Color.TRANSPARENT));
        android.view.WindowManager.LayoutParams lp = w.getAttributes();
        lp.width = android.view.WindowManager.LayoutParams.MATCH_PARENT;
        lp.height = android.view.WindowManager.LayoutParams.WRAP_CONTENT;
        w.setAttributes(lp);
    }

    /**
     * 弹窗滚动区封顶（show() 之前调）。
     *
     * <p>按滚动区实际可用宽度把内容量一遍：内容没超过上限就原样铺开；
     * 超了就把滚动区钉在上限高度，卡片内部滚，底部按钮始终留在可见区。
     *
     * <p>宽度要扣掉外壳吃掉的横向空间（外框 20dp×2 + 卡片内边距 22dp×2），
     * 以前按外框算少了 44dp，文字折行估少，首帧实际排出来比量出来的高，又得重排一次。
     *
     * @param shell 弹窗外壳根视图（已 inflate、还没挂到窗口）
     */
    public static void capScrollHeight(android.app.Activity act, android.view.View shell,
                                       int scrollId, int contentId,
                                       float maxRatio, int horizontalChromeDp) {
        if (act == null || shell == null) return;
        android.view.View scroll = shell.findViewById(scrollId);
        android.view.View content = shell.findViewById(contentId);
        if (scroll == null || content == null) return;
        android.util.DisplayMetrics dm = act.getResources().getDisplayMetrics();
        int width = dm.widthPixels - dp(act, horizontalChromeDp);
        content.measure(
                android.view.View.MeasureSpec.makeMeasureSpec(
                        width, android.view.View.MeasureSpec.EXACTLY),
                android.view.View.MeasureSpec.makeMeasureSpec(
                        0, android.view.View.MeasureSpec.UNSPECIFIED));
        int maxH = Math.round(dm.heightPixels * maxRatio);
        android.view.ViewGroup.LayoutParams lp = scroll.getLayoutParams();
        if (lp != null) lp.height = Math.min(content.getMeasuredHeight(), maxH);
    }

    /**
     * v555：白玻璃设置壳的窗口样式 —— 去掉系统 AlertDialog 的圆角白底，让壳自己的
     * 28dp 卡片贴边；宽度交给壳两侧 20dp 的 padding，高度按内容。
     *
     * <p>v600：量高封顶从 {@code OnShowListener} 挪到 show() 之前。以前弹窗已经开始
     * 做入场动画才 setLayoutParams，整窗再排一遍，动画第二帧 CPU 直接超标。
     */
    public static void styleGlassDialog(android.app.Activity act,
                                        androidx.appcompat.app.AlertDialog dlg,
                                        android.view.View shell) {
        if (act == null || dlg == null) return;
        applyGlassWindow(dlg);
        // 内容比屏幕高时只让卡片内部滚：壳的 NestedScrollView 先按实际内容量一遍，
        // 超过屏幕 66% 就钉在这个高度，底部按钮始终留在可见区。
        capScrollHeight(act, shell,
                com.mijia.devicesim.R.id.settings_scroll,
                com.mijia.devicesim.R.id.settings_content, 0.66f, 84);
    }

    /**
     * v546：单按钮提示框 —— 只告知，不产生分支。
     *
     * <p>「知道了」「确定」「关闭」这类只有一个按钮的弹窗，以前 14 处各写一遍 Builder，
     * 标题有没有、按钮文案、点外面关不关全看当时心情。统一到：一个正按钮、点外面可关、
     * 关掉时可带一个回调（比如「提示看完再刷新」）。</p>
     */
    public static void info(android.app.Activity act, CharSequence title, CharSequence msg) {
        info(act, title, msg, null, null);
    }

    /** 同上，按钮文案可定，关闭（含点外面）时回调。 */
    public static void info(android.app.Activity act, CharSequence title, CharSequence msg,
                            CharSequence okText, Runnable onDismiss) {
        if (act == null || act.isFinishing()) return;
        androidx.appcompat.app.AlertDialog.Builder b =
                new androidx.appcompat.app.AlertDialog.Builder(act);
        if (title != null && title.length() > 0) b.setTitle(title);
        b.setMessage(msg)
                .setPositiveButton(okText == null || okText.length() == 0 ? "知道了" : okText,
                        (d, w) -> {
                            if (onDismiss != null) onDismiss.run();
                        })
                .setOnCancelListener(d -> {
                    if (onDismiss != null) onDismiss.run();
                })
                .setCancelable(true);
        b.show();
    }

}
