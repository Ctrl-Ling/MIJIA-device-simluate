package com.mijia.devicesim.core;

/**
 * 夜间自查第 9 轮：点一次就要到位 —— 本地取不到时当场在线取一份，并且等这一趟的结果接着做。
 *
 * <p>「复制映射到同型号 → 自动匹配」那条入口以前拿的是 {@code SpecRepository.forModelClick}：
 * 它发出去的是异步请求、当场返回 null，界面于是立刻弹出「这台设备还没有 spec，先补全型号库再试」
 * 就结束了。网上的 spec 过一会确实落到了盘上，可这一次点击什么也没做，用户得自己想起来再点一次
 * —— 教训 3 说的就是这件事：让用户多走一步都算没修完。</p>
 *
 * <p>这里把「取一次 → 没有就取一份 → 回来了再取一次 → 还是没有再照实说」这段顺序收成一个纯函数，
 * 取数口与网络口都由调用方注入，JVM 单测能逐趟数清到底取了几次、发了几次请求
 * （见 {@code SpecAwaitTest}）。界面只在 {@link Callback} 里接结果。</p>
 */
public final class SpecAwait {

    private SpecAwait() {
    }

    /** 取一次：缓存 / Provider / 镜像 / 内置都算，取不到给 null。*/
    public interface Load {
        MiotSpec load();
    }

    /** 发起一次在线取；结果可能异步回来，由实现方负责切回主线程。*/
    public interface Fetch {
        void start(Done done);
    }

    public interface Done {
        void onResult(boolean ok, String reason);
    }

    public interface Callback {
        /** 取到了 spec 非空；没取到 spec 为 null，reason 是可以直接给用户看的原因原文。*/
        void onSpec(MiotSpec spec, String reason);
    }

    public static void run(Load load, Fetch fetch, Callback cb) {
        if (load == null || cb == null) return;
        MiotSpec first = load.load();
        if (first != null) {
            cb.onSpec(first, null);
            return;
        }
        if (fetch == null) {
            cb.onSpec(null, "本地没有这台设备的 spec");
            return;
        }
        fetch.start((ok, reason) -> {
            if (!ok) {
                cb.onSpec(null, why(reason));
                return;
            }
            // 取回来了也要再读一遍才算数：网络回调说成功不等于盘上这份能解析出来
            // （可能写到了别的型号名下，也可能只写进了镜像）。读不出来就到此为止，
            // 不再发第二次请求 —— 一次点击最多发一次网络，避免反复下那份 7MB 清单。
            MiotSpec again = load.load();
            if (again != null) {
                cb.onSpec(again, null);
                return;
            }
            cb.onSpec(null, "在线取回了 spec，但本地还是读不出来（可能写在别的型号名下）");
        });
    }

    /** 失败原因原样给用户，空的话也别用一句「操作失败」盖住（教训 6）。*/
    private static String why(String reason) {
        String s = reason == null ? "" : reason.trim();
        return s.isEmpty() ? "在线取 spec 失败，原因没返回" : s;
    }
}
