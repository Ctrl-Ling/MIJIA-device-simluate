/*
 * Author: Ctrl-Ling
 * Last Modified By: Ctrl-Ling
 * Last Modified At: 2026-11-26 16:37:14 +08:00
 */
package com.mijia.devicesim.core;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 型号库：model -> MIoT Spec。只认「该型号自己的」spec，命中即缓存。
 * <ol>
 *   <li>Provider / 本地镜像 / adb 目录里的 specs/&lt;model&gt;.json —— 用户导入或在线取到的；</li>
 *   <li>模块 apk 内置 assets/specs/&lt;model&gt;.json —— 出厂自带的常用型号。</li>
 * </ol>
 *
 * <p>铁律（用户 2026-11-26 明确）：没有就是没有 —— <b>绝不拿同族/同品牌型号的 spec 顶替</b>。
 * 本模块是让用户在没真机时体验该型号真实的控制界面和自动化选项，错 spec 会渲染出一整套
 * 假控件，比空白更误导。缺的时候在线按型号取（{@link SpecFetcher}），取不到就按缺失处理。
 */
public final class SpecRepository {

    private SpecRepository() {
    }

    public static final String ASSET_DIR = "specs";

    private static final Map<String, MiotSpec> sCache = new ConcurrentHashMap<>();

    public static MiotSpec forModel(Context ctx, String model) {
        return forModel(ctx, model, false);
    }

    /**
     * 运行期取 spec：本地没有就顺手让 {@link SpecFetcher} 去官方库按型号取真货。
     * 只给钩子用 —— 界面枚举型号库时用 {@link #forModel}，免得一屏几十个型号同时开下载。
     */
    public static MiotSpec forModelOnline(Context ctx, String model) {
        return forModel(ctx, model, true);
    }

    /**
     * 负缓存：型号键 → 这条判断的有效期（{@link Long#MAX_VALUE} = 「确认没有」，等 invalidate 作废）。
     *
     * <p>夜间自查第 35 轮以前这里是一个 Set：只要某趟读盘没拿到内容，就把这个型号钉成「本地没有」，
     * 直到进程重启或者用户点一下带 {@code invalidate} 的入口。可「这趟没读到结论」有两种
     * （Provider 超时 / 文件在但这次读不出来），它们的真相往往是「本来有，只是这次没读到」——
     * {@code ConfigChannel.readSpec} 的三态里 {@code UNREAD} / {@code FAILED} 正是这两种，
     * 冷启动时模块进程被 MIUI 摁着没起来、Provider 要先拉起进程再应答，800ms 一超时就是它。
     * 钉死以后面板一直空白，只有重进米家才好（红线「只在重启后生效」）。所以「没读到结论」的
     * 那一条只按 {@link #RETRY_UNREAD_MS} 有效，过一阵自己重试一次；「确实没有」照旧长期有效。</p>
     */
    private static final Map<String, Long> sMissing = new ConcurrentHashMap<>();

    /**
     * 「这趟没读到结论」的负缓存有效期。为什么不是直接不缓存：设备列表 {@code specOf()} 每帧都调
     * {@link #forModel}，一次都不缓就是每帧一次跨进程 —— 而且 {@code ContentResolver.call}
     * 会把没起来的模块进程拉起来，比读盘贵得多。30 秒是两头的折中：冷启动超时后最多等半分钟
     * 面板自己好（不用重进、不用点），最坏也只有「15 台各一条 / 30 秒」≈ 1 次/秒。
     */
    static final long RETRY_UNREAD_MS = 30_000L;

    /** 时钟。生产是系统时间；单测里换成固定值，用来证明「没读到」会过期重试、「确实没有」不会。*/
    interface Clock {
        long now();
    }

    static Clock sClock = new Clock() {
        @Override
        public long now() {
            return System.currentTimeMillis();
        }
    };
    /** 已经为这个型号试过在线取一次：失败后别在热路径上反复发请求。*/
    private static final java.util.Set<String> sFetchTried = java.util.concurrent.ConcurrentHashMap.newKeySet();

    private static MiotSpec forModel(Context ctx, String model, boolean allowFetch) {
        String k = key(model);
        if (k.isEmpty()) return null;
        MiotSpec cached = sCache.get(k);
        if (cached != null) return cached;
        return lookup(model, allowFetch, new CtxLookup(ctx));
    }

    /**
     * 夜间自查第 12 轮：缓存的键统一成「去空白 + 忽略大小写」。
     *
     * <p>v682 给 {@code loadJson} 补了大小写兜底（只认忽略大小写后完全相等的同一个型号），
     * 但三份缓存仍按原串做键、{@code invalidate} 也按原串删。于是「型号库里那条写的是
     * XIAOMI.AIRP.UA3、设备里填的是 xiaomi.airp.ua3」时：导入确实落盘了、也确实
     * {@code invalidate} 了，删的却是另一个键，负缓存还在 —— 回到映射设置照旧说「没有规格」，
     * 只有 {@code forModelClick}（放行一趟在线取）能绕过去，与用户「要点击在线取才可以」逐字对上。
     * 读盘按忽略大小写找、缓存却按精确串记，两端口径必须一致。</p>
     */
    private static String key(String model) {
        return model == null ? "" : model.trim().toLowerCase(java.util.Locale.ROOT);
    }

    /**
     * 夜间自查第 8 轮：取数口。生产环境读 Provider / 镜像 / 内置 asset；
     * JVM 单测注入计数用的假口，用来证明「哪一趟真的去取了」。
     *
     * <p>第 35 轮：多一个出参 —— 这一趟<b>有没有拿到确定结论</b>。读回 null 时它区分
     * 「确实没有」与「Provider 超时 / 文件在但这次读不出来」，负缓存要不要长期生效看它。</p>
     */
    interface Lookup {
        String load(String model, boolean[] inconclusive);

        void requestFetch(String model);
    }

    private static final class CtxLookup implements Lookup {
        private final Context ctx;

        CtxLookup(Context ctx) {
            this.ctx = ctx;
        }

        @Override
        public String load(String model, boolean[] inconclusive) {
            return loadJson(ctx, model, inconclusive);
        }

        @Override
        public void requestFetch(String model) {
            SpecFetcher.fetchForModel(ctx, model, null);
        }
    }

    /** 负缓存里这一条还算不算数：确认没有 = 永不过期；「这趟没读到结论」= 过期后放行重读一次。*/
    private static boolean stillMissing(String k, long now) {
        Long until = sMissing.get(k);
        if (until == null) return false;
        if (until == Long.MAX_VALUE || now < until) return true;
        sMissing.remove(k);
        return false;
    }

    /**
     * 夜间自查第 43 轮：负缓存里这一条是「确认没有」，还是「这趟没读到结论」。
     *
     * <p>这两态以前只在「有效期多长」上有区别，落到「要不要放行 / 要不要在线取」时又被当成同一件事。</p>
     */
    private static boolean confirmedAbsent(String k) {
        Long until = sMissing.get(k);
        return until != null && until == Long.MAX_VALUE;
    }

    /** 记一条负缓存。{@code conclusive} = 这趟确实问出了结论（没有就是没有）。*/
    private static void remember(String k, boolean conclusive) {
        sMissing.put(k, conclusive ? Long.MAX_VALUE : sClock.now() + RETRY_UNREAD_MS);
    }

    /** 取 spec 的完整顺序（缓存 → 负缓存闸 → 读本地 → 在线取一次）。见 {@code SpecLookupTest}。*/
    static MiotSpec lookup(String model, boolean allowFetch, Lookup look) {
        return lookup(model, allowFetch, look, null);
    }

    /**
     * @param conclusiveAbsent 出参（可空）：这一趟有没有问出「本地确认没有」这个结论。
     *                         第 44 轮的点击入口用它决定「要不要在线取」，不必为了同一个结论再读一趟盘。
     */
    private static MiotSpec lookup(String model, boolean allowFetch, Lookup look, boolean[] conclusiveAbsent) {
        // 夜间自查第 12 轮：键归一化（去空白 + 忽略大小写），与 loadJson 的查找口径一致
        String k = key(model);
        if (k.isEmpty() || look == null) return null;
        MiotSpec cached = sCache.get(k);
        if (cached != null) return cached;
        // 负缓存：本地确认没有、或解析不出来的型号，别每次都重走「跨进程查 Provider + 读 asset」。
        // 设备列表 getter 每帧都调 specOf()，一次没取到就会变成每帧一次 IPC。
        // 夜间自查第 35 轮：只有「真问出了结论」的那条长期有效；「这趟没读到」的过期自己放行，
        // 免得好好的 spec 被一次超时钉死到重启（红线「只在重启后生效」）。
        if (stillMissing(k, sClock.now())) {
            // 夜间自查第 8 轮：这一趟可能是「在线取」专用的放行（forModelOnline / forModelClick），
            // 而 sMissing 里那一条正是上一趟本地取失败刚记下的 —— 以前无条件 return null，
            // 于是在线取永远发不出去：界面点一下没反应、钩子侧也永远拿不到 spec，
            // 只有详情页那颗「在线取 spec」按钮（直接走 SpecFetcher）能成 —— 正是 v682 用户说的
            // 「还是不行，要点击在线取 spec 才可以」。这里只放行「还没为这个型号试过在线取」的，
            // 试过的继续走负缓存（异步结果落地时 SpecFetcher 会 invalidate，缓存随之作废）。
            if (!allowFetch || sFetchTried.contains(k)) {
                // 第 44 轮：这条负缓存本身就是「确认没有」，点击入口据此照样能发一次在线取
                if (conclusiveAbsent != null && confirmedAbsent(k)) conclusiveAbsent[0] = true;
                return null;
            }
            // 夜间自查第 43 轮：「这趟没读到结论」的那一条不许被「放行在线取」顺手抹掉。
            // 以前抹掉之后这一趟必然重读、然后靠 sFetchTried 记下「试过了」来挡住下一帧 ——
            // 43 轮起「没读到」不再占 sFetchTried（那一趟要留给真正该取的时候），
            // 于是每帧都会抹一次、读一次：设备列表 15 台 × 每帧一次 800ms 超时。
            // 「没读到」本来就只按 30 秒有效，到点自己重读，不需要这里提前放行。
            if (!confirmedAbsent(k)) return null;
            sMissing.remove(k);
        }
        boolean[] inconclusive = new boolean[1];
        String json = look.load(model, inconclusive);
        if (json == null) {
            // 夜间自查第 43 轮：**只有问出了结论的「没有」才去在线取**。
            //
            // 第 35 轮已经证明「没读到」不能钉成「本地没有」（负缓存要按 30 秒重试），
            // 但紧接着这一行还在拿同一个 NULL 当「本地没有」用 —— 两个口径打架：
            // 冷启动时模块进程被 MIUI 摁着没起来、{@code readSpec} 800ms 一超时就是 inconclusive，
            // 钩子里 {@code forModelOnline}（设备列表、造设备对象、读属性全走它）于是每台发一次
            // {@code fetchForModel}：整份型号清单（约 3MB 字符 / 12,338 条）白下一趟；
            // 更糟的是 {@code SpecFetcher.store} 拿到的是官方那份，落盘走 {@code importSpec}
            // 会覆盖用户自己导入 / 改过的同型号 spec（红线「用户设置被覆盖」）；
            // 而 {@code sFetchTried} 又被这一趟占掉，等 Provider 起来、真该取的时候反而取不了了。
            //
            // 口径：点击入口自己不靠这里 —— {@code forModelClick} 取不到会走
            // {@code DeviceEditActivity.fetchSpecThenRetry}（有「正在在线取」提示、失败给原因），
            // 「复制到同型号」走 {@code SpecAwait}（自己带网络口）。所以这条自动取只服务
            // 「本地确实没有」这一种；「这趟没读到」等 30 秒后重读，读到了就是读到了。
            if (allowFetch && !inconclusive[0] && sFetchTried.add(k)) {
                // 本地真没有：去官方库取一份真的。异步、同型号只跑一次；
                // 取不到就继续按缺失处理（页面空白也比假控件诚实），下次再打开会用取到的那份。
                look.requestFetch(model);
            }
            // 第 44 轮：把「这一趟问出了结论」（＝确认没有，可以取）带给点击入口
            if (conclusiveAbsent != null && !inconclusive[0]) conclusiveAbsent[0] = true;
            // 第 35 轮：Provider 超时 / 读失败不许钉成「本地没有」—— 那只是这一趟没读到。
            remember(k, !inconclusive[0]);
            return null;
        }
        try {
            MiotSpec spec = new MiotSpec(new JSONObject(json));
            if (!spec.isValid()) {
                // 内容在、但读侧判无效：重读同一份字节没用，等 invalidate（重新导入 / 删除）再判定。
                if (sMissing.get(k) == null) Log.w("spec 没有 services，按无效处理: " + model);
                remember(k, true);
                return null;
            }
            sCache.put(k, spec);
            return spec;
        } catch (Throwable t) {
            remember(k, true);
            Log.e("spec 解析失败 " + model, t);
            return null;
        }
    }

    /**
     * v681：用户刚在型号库补全/删掉 spec 后，界面要立刻按新数据来。
     *
     * <p>{@link #forModel} 有负缓存：型号一旦被判定「本地没有」就记进 {@code sMissing}，
     * 之后同一个进程里再也不读盘。于是「按提示补全了型号库，回到映射设置还提示没有规格」——
     * 补全本身是成功的，是缓存没作废。这里先作废再取，只给点击入口用。
     */
    public static MiotSpec forModelRefresh(Context ctx, String model) {
        invalidate(model);
        return forModel(ctx, model, false);
    }

    /**
     * v682：点击入口专用 —— 先作废缓存、本地取；本地没有就当场发一次在线取。
     *
     * <p>用户实测：补全型号库那条路对他们不直观，真正管用的是详情页的「在线取 spec」。
     * 于是把同一步搬到这里：入口自己先把网上的取回来，取到返回非空，取不到仍返回 null
     * （异步落地，下一次点击就命中）。</p>
     */
    public static MiotSpec forModelClick(Context ctx, String model) {
        if (ctx == null || model == null || model.trim().isEmpty()) return null;
        return forModelClick(model.trim(), new CtxLookup(ctx));
    }

    /**
     * 夜间自查第 44 轮：一趟点击只许读一趟盘。
     *
     * <p>v682 的写法是「{@link #forModelRefresh} 本地取一趟，没有就再 {@code forModel(..., true)}
     * 走一整趟 {@link #lookup}」。第 43 轮把「要不要在线取」的判据收进 {@code lookup} 之后，
     * 第二趟唯一还没白花的只剩「在『确认没有』时发一次 requestFetch」——它自己那一趟读盘
     * （一次 Provider 调用、最长 800ms 超时窗口 ＋ {@code listSpecs} 一次 ＋ 内置资产枚举一轮）
     * 全是重复劳动：同一份盘、同一个结论，一秒内量两遍。</p>
     *
     * <p>更糟的是「量两遍、第二遍盖掉第一遍」：第一趟已经问出「确认没有」（负缓存记
     * {@code Long.MAX_VALUE}），第二趟若恰好 Provider 超时，{@code remember(k, false)} 会把这条
     * 结论降级成「没读到」的 30 秒有效期 —— 一个确认没有的型号于是每半分钟重读一次盘；
     * 反过来，那一趟也会因为 {@code inconclusive} 而**把在线取整个吞掉**：用户点了没反应。</p>
     *
     * <p>所以这里只读一趟，把「这一趟有没有问出结论」当出参带出来，在线取仍只在「确认没有」时发
     * （与第 43 轮同一条尺子）；「没读到」不发、等 {@link #RETRY_UNREAD_MS} 自己重读。
     * 坏文件（内容在、读侧判无效）仍然不触发在线取，与改前一致。</p>
     */
    static MiotSpec forModelClick(String model, Lookup look) {
        final String want = model == null ? "" : model.trim();
        if (want.isEmpty()) return null;
        invalidate(want);
        boolean[] absent = new boolean[1];
        MiotSpec local = lookup(want, false, look, absent);
        if (local != null) return local;
        String k = key(want);
        if (absent[0] && !k.isEmpty() && sFetchTried.add(k) && look != null) look.requestFetch(want);
        return null;
    }

    public static void clearCache() {
        sCache.clear();
        sMissing.clear();
        sFetchTried.clear();
    }

    private static volatile boolean sWatchingSpec;

    /**
     * 夜间自查第 20 轮：米家进程侧的 spec 正缓存需要一条<b>跨进程</b>作废入口。
     *
     * <p>Provider 每次 {@code CALL_PUT_SPEC} / {@code CALL_DELETE_SPEC} 都会
     * {@code notify(PATH_SPEC)}，可米家进程里的 {@link ConfigRepository} 只注册了
     * {@code PATH_CONFIG} 这一个观察者 —— 于是用户在模块界面重新导入 / 换掉 / 删掉某型号的 spec，
     * 只有模块进程走 {@code invalidate}，米家进程的 {@code sCache} 里那份旧的照样命中：
     * 面板、自动化选项全按旧 spec 渲染，直到米家进程重启（正是红线「只在重启后生效」，同 v681）。
     * 这里补上观察者，收到 PATH_SPEC 变化就把三份缓存一起清掉，下一趟自然重读 Provider。</p>
     *
     * <p>只清不清空磁盘、不改任何写入路径；装不上时记一笔并返回 false，不影响启动。</p>
     */
    public static boolean watchSpecChanges(Context ctx) {
        if (ctx == null) return false;
        if (sWatchingSpec) return true;
        try {
            android.database.ContentObserver observer = new android.database.ContentObserver(
                    new android.os.Handler(android.os.Looper.getMainLooper())) {
                @Override
                public void onChange(boolean selfChange, android.net.Uri uri) {
                    // 型号库里哪一条变了从 notify 上看不出来，整份作废最省事：
                    // 下一次取 spec 会重新走 Provider（并顺手刷新本进程镜像）。
                    clearCache();
                }
            };
            ctx.getContentResolver().registerContentObserver(
                    ConfigChannel.uri(Consts.PATH_SPEC), false, observer);
            sWatchingSpec = true;
            return true;
        } catch (Throwable t) {
            Log.e("spec 变更监听装不上：模块界面改过 spec 后要等米家进程重启才生效", t);
            return false;
        }
    }

    /** 某个型号的 spec 变了（在线取到 / 重新导入 / 删除），丢掉它的缓存。*/
    public static void invalidate(String model) {
        // 夜间自查第 12 轮：按归一化键删 —— 导入 / 删除 / 还原 / 在线取落地都走这里，
        // 型号库里那条的大小写与设备里填的不一致时，也必须把同一份缓存的三个键都作废。
        String k = key(model);
        if (k.isEmpty()) return;
        sCache.remove(k);
        // 新版本到了 / 重新导入了 / 被删了：负缓存和「试过下载」的标记一起作废，
        // 否则这台型号会一直被当成「本地没有」。
        sMissing.remove(k);
        sFetchTried.remove(k);
    }

    /** 本地有没有该型号自己的 spec（只看本地，不触发联网）。*/
    public static boolean hasLocal(Context ctx, String model) {
        return model != null && !model.isEmpty() && loadJson(ctx, model) != null;
    }

    /**
     * 夜间自查第 34 轮：一条来源。真正调用 {@link #get()} 时才发 IPC / 读 asset ——
     * 逐份试读不能提前把所有来源都读一遍（每帧都会取 spec，多读一次就多一次跨进程）。
     */
    interface Src {
        String get();
    }

    /**
     * 夜间自查第 34 轮：**一份读不回来的内容不许挡住后面能用的那份**。
     *
     * <p>以前 {@link #loadJson} 是「谁先回非 null 就用谁」，于是 Provider 里那份空壳
     * （旧版本只验 JSON 语法时导进去的、被截断后仍能解析的、手工改坏的）会挡住同型号的
     * 内置 assets 与其它副本：{@link #lookup} 解析出来判无效、记进负缓存，面板永久空白 ——
     * 而型号库里那份是「有」的，内置那份也是好的。</p>
     *
     * <p>判据不另写：就是读侧那把 {@link MiotSpec#whyUnusable}。能用的立即返回，
     * 读不回来的记一笔原因再换下一份；全都读不回来回 null（与以前一致，不会伪造内容）。</p>
     */
    static String firstUsable(String model, Src... srcs) {
        for (Src s : srcs) {
            if (s == null) continue;
            String json = s.get();
            if (json == null) continue;
            String bad;
            try {
                bad = MiotSpec.whyUnusable(new JSONObject(json));
            } catch (Throwable t) {
                bad = "不是合法 JSON：" + t;
            }
            if (bad.isEmpty()) return json;
            Log.w("这份 spec 读不回来，换下一份: " + model + " —— " + bad);
        }
        return null;
    }

    private static String loadJson(Context ctx, String model) {
        return loadJson(ctx, model, null);
    }

    /**
     * @param inconclusive 出参：读回 null 时告诉调用方「这一趟没读到结论」（Provider 超时 / 文件在
     *                     但这次读不出来），而不是「确实没有」。内置 asset 与目录枚举都是本地读，
     *                     它们找不到就是真的没有，不参与这个标记。
     */
    private static String loadJson(Context ctx, String model, boolean[] inconclusive) {
        if (inconclusive != null) inconclusive[0] = false;
        // 夜间自查第 34 轮：三段都按「读得回来才算」逐份试，坏的那份不许挡住后面能用的那份
        boolean[] providerSaid = new boolean[1];
        String json = firstUsable(model, () -> ConfigChannel.readSpec(ctx, model, providerSaid));
        if (json != null) return json;
        json = firstUsable(model,
                () -> ModuleContext.readAsset(ctx, ASSET_DIR + "/" + model + ".json")); // 内置
        if (json != null) return json;
        // v682：型号大小写/首尾空格不一致造成的「明明导入了却找不到」。
        // 只认忽略大小写后完全相等的同一个型号，仍然不拿同族型号顶替。
        String want = model.trim();
        boolean aliasUnread = false;
        for (String m : knownModels(ctx)) {
            if (m.equalsIgnoreCase(want)) {
                final String alias = m;
                boolean[] aliasSaid = new boolean[1];
                json = firstUsable(model,
                        () -> ConfigChannel.readSpec(ctx, alias, aliasSaid),
                        () -> ModuleContext.readAsset(ctx, ASSET_DIR + "/" + alias + ".json"));
                if (json != null) return json;
                aliasUnread |= aliasSaid[0];
            }
        }
        if (inconclusive != null) inconclusive[0] = providerSaid[0] || aliasUnread;
        return null;
    }

    /** 内置 + 已导入的全部型号名（去掉 .json）。*/
    public static List<String> knownModels(Context ctx) {
        LinkedHashSet<String> out = new LinkedHashSet<>();
        try {
            String manifest = ConfigChannel.listSpecs(ctx);
            if (manifest != null) {
                JSONArray a = new JSONArray(manifest);
                for (int i = 0; i < a.length(); i++) out.add(a.optJSONObject(i).optString("model"));
            }
        } catch (Throwable ignored) {
        }
        for (String name : ModuleContext.listAssetDir(ctx, ASSET_DIR)) {
            if (name.endsWith(".json")) out.add(name.substring(0, name.length() - 5));
        }
        out.remove("");
        // 第 25 轮：清单按读侧同一把尺子合并。内置 assets 与导入的那份也可能只差大小写，
        // 合并前「导出全库 spec / 型号库行数」都会把同一型号算两次。
        ArrayList<String> merged = new ArrayList<>();
        for (java.util.List<String> group : SpecMirror.byModel(out).values()) merged.add(group.get(0));
        return merged;
    }

    /** 型号卡片上的摘要：设备类型、服务数、可写属性数。*/
    public static String describe(Context ctx, String model) {
        MiotSpec spec = forModel(ctx, model);
        if (spec == null) return "无 spec（面板可能空白，需先导入）";
        int writable = 0;
        for (MiotSpec.Prop p : spec.allProps()) if (p.writable()) writable++;
        return MiotLabels.typeLabel(spec.category()) + " · " + spec.services.size() + " 服务 · "
                + spec.allProps().size() + " 属性（可写 " + writable + "）";
    }

    public static String urnFor(Context ctx, String model) {
        MiotSpec spec = forModel(ctx, model);
        return spec == null ? "" : spec.urn;
    }

    public static boolean importSpec(Context ctx, String model, String json) {
        return importSpec(ctx, model, json, null);
    }

    /**
     * 夜间自查第 32 轮：入库前也用读侧那把尺子量一遍，并把「为什么没入库」原文带出去。
     *
     * <p>以前这里只验 JSON 语法，于是 {@code {"type":…,"services":[]}} 这种空壳能落盘、
     * 回执还数成「入库 1 个型号」；而 {@link #lookup} 判它 {@code isValid() == false}，
     * 每次读都当「没有规格」—— 写进去了、读不回来，正是教训 1 说的假成功。
     * 判据不另写一份：直接问 {@link MiotSpec#whyUnusable}，它就是 {@code isValid()} 的同一把尺子。</p>
     *
     * @param why 非 null 时把第一条失败原因写进去（给导入回执用，不用「操作失败」一句盖住）
     */
    public static boolean importSpec(Context ctx, String model, String json, StringBuilder why) {
        if (ctx == null || model == null || json == null) return false;
        JSONObject raw;
        try {
            raw = new JSONObject(json); // 先验一遍语法，坏数据不入库
        } catch (Throwable t) {
            Log.w("导入的 spec 不是合法 JSON: " + t);
            note(why, "不是合法 JSON：" + t);
            return false;
        }
        String bad = MiotSpec.whyUnusable(raw);
        if (!bad.isEmpty()) {
            Log.w("导入的 spec 读不回来，已拦住: " + model + " —— " + bad);
            note(why, model + "：" + bad);
            return false;
        }
        // 米家进程里拿不到本模块的 Provider（Unknown authority），那边只走本地镜像；
        // 本模块自己的界面进程走 Provider，型号库列表才看得见、管得了。
        if (Consts.TARGET_PACKAGE.equals(ctx.getPackageName())) {
            note(why, writeFailNote(model, "导入只能在模块自己的界面里做，现在跑在米家进程"));
            return false;
        }
        // 夜间自查第 33 轮：写盘失败也要带原文。以前这里只拿 boolean，失败时 why 空着，
        // 界面就落成「另 1 份没导入：」（冒号后空白）或「没有导入任何型号：文件里没有可入库的
        // spec」—— 真相是配置通道一次都没写进去（v675–v678 那串事故的原形）。
        String err = ConfigChannel.writeSpecError(ctx, model, json);
        if (err == null) {
            // v681：以前只清 sCache，负缓存 sMissing 留着 —— 补全完当场打开映射设置仍然说「没有规格」，
            // 必须重启应用才生效。invalidate 三个集合一起清。
            invalidate(model);
            return true;
        }
        note(why, writeFailNote(model, err));
        return false;
    }

    /**
     * 写盘失败的那句原文：型号 + 「没能写进配置通道」+ 通道给的原因。
     *
     * <p>原因缺失（老版 Provider 没给、异常消息为 null）时也不许留空 —— 空着会让回执
     * 变成「另 N 份没导入：」，用户看不到任何线索（教训 6）。</p>
     */
    public static String writeFailNote(String model, String err) {
        String m = model == null ? "" : model.trim();
        String e = err == null ? "" : err.trim();
        if (e.isEmpty()) e = "配置通道没有给出原因（服务没起来或 authority 不匹配）";
        return (m.isEmpty() ? "" : m + "：") + "没能写进配置通道 —— " + e;
    }

    private static void note(StringBuilder why, String text) {
        if (why == null || text == null || why.length() > 0) return;
        why.append(text);
    }

    /**
     * 移除一份导入的 spec。
     * 只删 Provider 里那份：内置 assets 是随 apk 出厂的，删不掉也不该删，
     * 所以移除以后 {@link #forModel} 仍会退回内置版本，界面上会如实说明。
     */
    public static boolean deleteSpec(Context ctx, String model) {
        return deleteSpecCount(ctx, model) != ConfigChannel.DELETE_FAILED;
    }

    /** {@link ConfigChannel#DELETE_FAILED} / {@link ConfigChannel#DELETE_UNKNOWN} 的转发，界面对齐用。*/
    public static final int DELETE_FAILED = ConfigChannel.DELETE_FAILED;
    public static final int DELETE_UNKNOWN = ConfigChannel.DELETE_UNKNOWN;

    /**
     * 夜间自查第 24 轮：删除也回「删掉了几份」。
     *
     * <p>老接口只回布尔，Provider 侧「本来就没有」也回 true，界面于是对没导入过的型号
     * 照旧说「已删除」；一次删掉两份大小写兄弟时更是一个字不提。份数带回调用方后，
     * 界面才能分清「删了 N 份 / 本来就没有 / 没删成」。</p>
     *
     * @return &gt;= 0 删掉的份数；{@link #DELETE_UNKNOWN} 删成功但没拿到份数；
     *         {@link #DELETE_FAILED} 没删成（通道不可用 / Provider 拒绝）
     */
    public static int deleteSpecCount(Context ctx, String model) {
        if (ctx == null || model == null || model.isEmpty()) return DELETE_FAILED;
        invalidate(model);
        if (Consts.TARGET_PACKAGE.equals(ctx.getPackageName())) return DELETE_FAILED;
        int dropped = ConfigChannel.deleteSpecCount(ctx, model);
        if (dropped != DELETE_FAILED) {
            // 夜间自查第 13 轮：删除只删了 Provider 那份，本进程镜像里 readSpec 读穿时
            // 写下的副本还在 —— readSpec 依次走「根兜底 → Provider → 本进程镜像」，
            // 前两路都空了，最后一步又把刚删的 spec 原样取回来，界面表现是「删了还在」。
            // Provider 侧确认删成功后，把本进程镜像一起作废；删不掉的（文件锁/权限）照实记数。
            int purged = SpecMirror.purge(ctx.getFilesDir(), model);
            if (purged > 0) Log.d("删除 spec 后清掉本进程镜像 " + purged + " 份: " + model);
            invalidate(model);   // 删完重新判定：退回内置版本，或确认真的没有
        }
        return dropped;
    }

}
